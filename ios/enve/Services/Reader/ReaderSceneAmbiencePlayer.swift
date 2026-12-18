#if os(iOS)
import AVFoundation
import Combine
import Foundation
import Observation

/// Plays a bundled ambient loop while reading silently. It never starts, pauses or resumes narration.
@MainActor
@Observable
final class ReaderSceneAmbiencePlayer {
    static let shared = ReaderSceneAmbiencePlayer()

    enum Mode: Equatable {
        case preview, playing
    }

    static let previewDuration: TimeInterval = 8
    static let sleepTimerChoices = [15, 30, 60]
    private static let crossfade: TimeInterval = 2.5
    private static let stopFade: TimeInterval = 1.5
    private static let sleepFade: TimeInterval = 12
    private static let duckFade: TimeInterval = 0.6
    private static let duckFactor = 0.3
    private static let fadeSteps = 20

    private(set) var presetID: String?
    private(set) var mode: Mode?
    private(set) var relativeVolume = 0.35
    private(set) var sleepDeadline: Date?
    private(set) var isDucked = false
    private(set) var glimpse: ReaderSceneGlimpse?
    private(set) var errorMessage: String?
    private(set) var streamID: UUID?
    private(set) var localSoundID: UUID?
    private(set) var isStreamBuffering = false

    @ObservationIgnored private var player: AVAudioPlayer?
    @ObservationIgnored private var streamPlayer: AVPlayer?
    @ObservationIgnored private var streamRamp: Task<Void, Never>?
    @ObservationIgnored private var streamObservers = Set<AnyCancellable>()
    @ObservationIgnored private var fadingOut: [ObjectIdentifier: AVAudioPlayer] = [:]
    @ObservationIgnored private var previewTask: Task<Void, Never>?
    @ObservationIgnored private var sleepTask: Task<Void, Never>?
    @ObservationIgnored private var narrationPlaying = false
    @ObservationIgnored private var speechPlaying = false
    @ObservationIgnored private var speechCancellable: AnyCancellable?
    @ObservationIgnored private var cancellables = Set<AnyCancellable>()

    private init(playback: any PlaybackControlling = ActivePlayback.controller) {
        playback.snapshots
            .map(\.isPlaying)
            .removeDuplicates()
            .receive(on: RunLoop.main)
            .sink { [weak self] isPlaying in
                self?.narrationPlaying = isPlaying
                self?.updateDucking()
            }
            .store(in: &cancellables)

        NotificationCenter.default.publisher(for: AVAudioSession.interruptionNotification)
            .compactMap { notification -> AVAudioSession.InterruptionType? in
                guard let raw = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt else { return nil }
                return AVAudioSession.InterruptionType(rawValue: raw)
            }
            .filter { $0 == .began }
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in self?.releaseImmediately() }
            .store(in: &cancellables)

        // Unplugged headphones would otherwise move the loop to the speaker.
        NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification)
            .compactMap { notification -> AVAudioSession.RouteChangeReason? in
                guard let raw = notification.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt else { return nil }
                return AVAudioSession.RouteChangeReason(rawValue: raw)
            }
            .filter { $0 == .oldDeviceUnavailable }
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in self?.releaseImmediately() }
            .store(in: &cancellables)

        NotificationCenter.default.publisher(for: AVAudioSession.mediaServicesWereResetNotification)
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in
                guard let self, isActive else { return }
                releaseImmediately()
                errorMessage = "Sound stopped after an audio reset. Tap Play to start it again."
            }
            .store(in: &cancellables)
    }

    var isActive: Bool { mode != nil }

    /// Lowers the loop while the reader's own speech plays; pass the current reader's TTS state.
    func followSpeech(_ isSpeaking: AnyPublisher<Bool, Never>) {
        speechCancellable = isSpeaking
            .removeDuplicates()
            .receive(on: RunLoop.main)
            .sink { [weak self] speaking in
                self?.speechPlaying = speaking
                self?.updateDucking()
            }
    }

    func preview(_ preset: AmbientAudioPreset, volume: Double) {
        guard !(mode == .playing && presetID == preset.id) else { return }
        start(preset, volume: volume, mode: .preview)
    }

    func play(_ preset: AmbientAudioPreset, volume: Double) {
        start(preset, volume: volume, mode: .playing)
    }

    func play(_ sound: ReaderLocalSound, from url: URL, volume: Double) {
        startLoop(url: url, title: sound.title, presetID: nil, localSoundID: sound.id, volume: volume, mode: .playing)
    }

    /// Without explicit confirmation a scene only crossfades sound that is already audible; it never starts sound on its own.
    func switchScene(to ambience: ReaderSceneAmbience?, startingSound: Bool) {
        guard mode == .playing || startingSound else { return }
        guard let ambience, let preset = AmbientAudioPresets.preset(id: ambience.presetID) else {
            if mode == .playing { stop() }
            return
        }
        start(preset, volume: ambience.relativeVolume, mode: .playing)
    }

    /// Streams start only from an explicit tap and are dropped, never retried, when the connection fails.
    func play(_ stream: ReaderStreamSource, volume: Double) {
        guard !ProfileSwitchCoordinator.shared.isLocked,
              ReaderStreamSource.publicHTTPSURL(from: stream.url.absoluteString) == stream.url
        else {
            errorMessage = "\(stream.title) isn’t available for this profile."
            return
        }
        previewTask?.cancel()
        previewTask = nil
        errorMessage = nil
        fadeOut(player, duration: Self.crossfade)
        player = nil
        presetID = nil
        localSoundID = nil
        fadeOutStream(duration: Self.crossfade)
        relativeVolume = min(max(volume, 0), 1)

        let item = AVPlayerItem(url: stream.url)
        let next = AVPlayer(playerItem: item)
        next.volume = 0
        streamPlayer = next
        streamID = stream.id
        isStreamBuffering = true
        mode = .playing

        item.publisher(for: \.status)
            .filter { $0 == .failed }
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in self?.failStream("\(stream.title) couldn’t connect.") }
            .store(in: &streamObservers)
        next.publisher(for: \.timeControlStatus)
            .receive(on: RunLoop.main)
            .sink { [weak self] status in self?.isStreamBuffering = status == .waitingToPlayAtSpecifiedRate }
            .store(in: &streamObservers)
        NotificationCenter.default.publisher(for: AVPlayerItem.failedToPlayToEndTimeNotification, object: item)
            .merge(with: NotificationCenter.default.publisher(for: AVPlayerItem.didPlayToEndTimeNotification, object: item))
            .map { _ in () }
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in self?.failStream("\(stream.title) disconnected.") }
            .store(in: &streamObservers)
        next.play()
        rampStream(over: Self.crossfade)
    }

    func setVolume(_ volume: Double) {
        relativeVolume = min(max(volume, 0), 1)
        player?.setVolume(targetVolume, fadeDuration: 0.2)
        if streamRamp == nil { streamPlayer?.volume = targetVolume }
    }

    func setSleepTimer(minutes: Int?) {
        sleepTask?.cancel()
        sleepTask = nil
        guard let minutes, mode == .playing else {
            sleepDeadline = nil
            return
        }
        let total = TimeInterval(minutes * 60)
        sleepDeadline = Date().addingTimeInterval(total)
        sleepTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(max(total - Self.sleepFade, 0)))
            guard !Task.isCancelled else { return }
            self?.stop(fade: Self.sleepFade)
        }
    }

    func stop() {
        stop(fade: Self.stopFade)
    }

    func showGlimpse(for presetID: String) {
        guard let weather = ReaderSceneWeather(ambientPresetID: presetID) else { return }
        glimpse = ReaderSceneGlimpse(weather: weather, startedAt: Date())
    }

    func clearError() {
        errorMessage = nil
    }

    private var targetVolume: Float {
        Float(relativeVolume * (isDucked ? Self.duckFactor : 1))
    }

    private func start(_ preset: AmbientAudioPreset, volume: Double, mode: Mode) {
        startLoop(url: preset.url, title: preset.title, presetID: preset.id, localSoundID: nil, volume: volume, mode: mode)
    }

    private func startLoop(url: URL?, title: String, presetID: String?, localSoundID: UUID?, volume: Double, mode: Mode) {
        previewTask?.cancel()
        previewTask = nil
        errorMessage = nil
        relativeVolume = min(max(volume, 0), 1)

        if self.presetID == presetID, self.localSoundID == localSoundID, let player {
            player.setVolume(targetVolume, fadeDuration: 0.4)
        } else {
            guard let url, let next = try? AVAudioPlayer(contentsOf: url) else {
                errorMessage = "\(title) couldn’t be played."
                return
            }
            next.numberOfLoops = -1
            next.volume = 0
            next.prepareToPlay()
            let hadSound = player != nil || streamPlayer != nil
            fadeOut(player, duration: Self.crossfade)
            fadeOutStream(duration: Self.crossfade)
            guard next.play() else {
                errorMessage = "\(title) couldn’t be played."
                clearState(fade: 0)
                return
            }
            next.setVolume(targetVolume, fadeDuration: hadSound ? Self.crossfade : 1)
            player = next
            self.presetID = presetID
            self.localSoundID = localSoundID
        }

        self.mode = mode
        if mode == .preview {
            sleepTask?.cancel()
            sleepDeadline = nil
            previewTask = Task { [weak self] in
                try? await Task.sleep(for: .seconds(Self.previewDuration))
                guard !Task.isCancelled else { return }
                self?.stop()
            }
        }
    }

    private func stop(fade: TimeInterval) {
        fadeOut(player, duration: fade)
        clearState(fade: fade)
    }

    private func clearState(fade: TimeInterval) {
        previewTask?.cancel()
        previewTask = nil
        sleepTask?.cancel()
        sleepTask = nil
        player = nil
        presetID = nil
        localSoundID = nil
        mode = nil
        sleepDeadline = nil
        fadeOutStream(duration: fade)
    }

    private func rampStream(over duration: TimeInterval) {
        streamRamp?.cancel()
        guard let stream = streamPlayer else { return }
        let start = stream.volume
        streamRamp = Task { [weak self, weak stream] in
            for step in 1...Self.fadeSteps {
                try? await Task.sleep(for: .seconds(duration / Double(Self.fadeSteps)))
                guard !Task.isCancelled, let self, let stream else { return }
                stream.volume = start + (targetVolume - start) * Float(step) / Float(Self.fadeSteps)
            }
            self?.streamRamp = nil
        }
    }

    private func fadeOutStream(duration: TimeInterval) {
        streamRamp?.cancel()
        streamRamp = nil
        streamObservers.removeAll()
        guard let outgoing = streamPlayer else { return }
        streamPlayer = nil
        streamID = nil
        isStreamBuffering = false
        let start = outgoing.volume
        Task {
            if duration > 0, start > 0 {
                for step in 1...Self.fadeSteps {
                    try? await Task.sleep(for: .seconds(duration / Double(Self.fadeSteps)))
                    outgoing.volume = start * (1 - Float(step) / Float(Self.fadeSteps))
                }
            }
            outgoing.pause()
            outgoing.replaceCurrentItem(with: nil)
        }
    }

    private func failStream(_ message: String) {
        guard streamPlayer != nil else { return }
        clearState(fade: 0)
        errorMessage = message
    }

    private func fadeOut(_ outgoing: AVAudioPlayer?, duration: TimeInterval) {
        guard let outgoing else { return }
        let key = ObjectIdentifier(outgoing)
        fadingOut[key] = outgoing
        outgoing.setVolume(0, fadeDuration: duration)
        Task { [weak self] in
            try? await Task.sleep(for: .seconds(duration))
            self?.fadingOut.removeValue(forKey: key)?.stop()
        }
    }

    private func updateDucking() {
        let ducked = narrationPlaying || speechPlaying
        guard ducked != isDucked else { return }
        isDucked = ducked
        player?.setVolume(targetVolume, fadeDuration: Self.duckFade)
        rampStream(over: Self.duckFade)
    }

    // Interruptions and lost routes release the sound instead of resuming it later.
    private func releaseImmediately() {
        guard player != nil || streamPlayer != nil else { return }
        player?.stop()
        clearState(fade: 0)
        fadingOut.values.forEach { $0.stop() }
        fadingOut.removeAll()
    }
}
#endif
