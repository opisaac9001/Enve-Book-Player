#if os(iOS)
import AVFoundation
import Foundation
import Observation

@MainActor
@Observable
final class ReaderVoiceRecorder {
    enum Phase: Equatable {
        case idle, requesting, recording, reviewing, denied, failed
    }

    private struct PlaybackHold {
        let wasPlaying: Bool
        let bookID: String?
        let category: AVAudioSession.Category
        let mode: AVAudioSession.Mode
        let policy: AVAudioSession.RouteSharingPolicy
        let options: AVAudioSession.CategoryOptions
        var interrupted = false
    }

    static let maximumDuration: TimeInterval = 600
    static let levelCount = 36

    private(set) var phase: Phase = .idle
    private(set) var elapsed: TimeInterval = 0
    private(set) var levels: [Float] = []
    private(set) var playingNoteID: UUID?

    @ObservationIgnored private let playback: any PlaybackControlling
    @ObservationIgnored private var recorder: AVAudioRecorder?
    @ObservationIgnored private var player: AVAudioPlayer?
    @ObservationIgnored private var meterTask: Task<Void, Never>?
    @ObservationIgnored private var replayTask: Task<Void, Never>?
    @ObservationIgnored private var hold: PlaybackHold?
    @ObservationIgnored private var pendingRestore: Task<Void, Never>?
    @ObservationIgnored private var observers: [any NSObjectProtocol] = []
    @ObservationIgnored private var isClosed = false

    init(playback: any PlaybackControlling) {
        self.playback = playback
        let reset = AVAudioSession.mediaServicesWereResetNotification
        observers = [AVAudioSession.interruptionNotification, reset].map { name in
            NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] notification in
                let rawType = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
                guard name == reset || rawType.flatMap(AVAudioSession.InterruptionType.init) == .began else { return }
                MainActor.assumeIsolated { self?.interrupt() }
            }
        }
    }

    nonisolated static func level(fromDecibels decibels: Float) -> Float {
        guard decibels.isFinite else { return 0 }
        return min(1, max(0, (decibels + 50) / 50))
    }

    func record(to url: URL) async {
        guard phase != .recording, phase != .reviewing, phase != .requesting else { return }
        phase = .requesting
        guard await AVAudioApplication.requestRecordPermission() else {
            phase = .denied
            return
        }
        await pendingRestore?.value
        guard !isClosed else { return }
        stopReplay(endingHold: false)
        beginHold()
        do {
            try await configureSession {
                let session = AVAudioSession.sharedInstance()
                try session.setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker])
                try session.setActive(true)
            }
            guard !isClosed, hold?.interrupted == false else {
                endHold()
                phase = .failed
                return
            }
            let recorder = try AVAudioRecorder(url: url, settings: [
                AVFormatIDKey: kAudioFormatMPEG4AAC,
                AVSampleRateKey: 44_100,
                AVNumberOfChannelsKey: 1,
                AVEncoderAudioQualityKey: AVAudioQuality.medium.rawValue
            ])
            recorder.isMeteringEnabled = true
            guard recorder.record(forDuration: Self.maximumDuration) else { throw CocoaError(.fileWriteUnknown) }
            self.recorder = recorder
            elapsed = 0
            levels = []
            phase = .recording
            startMetering()
        } catch {
            endHold()
            phase = .failed
        }
    }

    func stop() {
        guard phase == .recording, let recorder else { return }
        meterTask?.cancel()
        elapsed = max(elapsed, recorder.currentTime)
        recorder.stop()
        phase = .reviewing
    }

    func conclude() {
        meterTask?.cancel()
        recorder?.stop()
        recorder?.deleteRecording()
        recorder = nil
        elapsed = 0
        levels = []
        phase = .idle
        endHold()
    }

    func togglePlay(_ note: ReaderVoiceNote, url: URL) {
        if playingNoteID == note.id {
            stopReplay()
            return
        }
        guard phase != .recording, phase != .reviewing, phase != .requesting else { return }
        stopReplay(endingHold: false)
        beginHold()
        guard let player = try? AVAudioPlayer(contentsOf: url), player.play() else {
            endHold()
            return
        }
        self.player = player
        playingNoteID = note.id
        replayTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(250))
                guard let self, self.player === player else { return }
                if !player.isPlaying {
                    self.stopReplay()
                    return
                }
            }
        }
    }

    func close() {
        isClosed = true
        stopReplay(endingHold: false)
        conclude()
        for observer in observers { NotificationCenter.default.removeObserver(observer) }
        observers = []
    }

    private func interrupt() {
        hold?.interrupted = true
        stop()
        stopReplay()
    }

    private func stopReplay(endingHold: Bool = true) {
        replayTask?.cancel()
        replayTask = nil
        guard let player else { return }
        player.stop()
        self.player = nil
        playingNoteID = nil
        if endingHold { endHold() }
    }

    private func startMetering() {
        meterTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(80))
                guard let self, let recorder = self.recorder, self.phase == .recording else { return }
                guard recorder.isRecording else {
                    self.phase = .reviewing
                    return
                }
                recorder.updateMeters()
                self.elapsed = recorder.currentTime
                let level = Self.level(fromDecibels: recorder.averagePower(forChannel: 0))
                self.levels = Array((self.levels + [level]).suffix(Self.levelCount))
            }
        }
    }

    private func beginHold() {
        guard hold == nil else { return }
        let session = AVAudioSession.sharedInstance()
        hold = PlaybackHold(
            wasPlaying: playback.isPlaying,
            bookID: playback.currentBook?.stableId,
            category: session.category,
            mode: session.mode,
            policy: session.routeSharingPolicy,
            options: session.categoryOptions
        )
        if playback.isPlaying { playback.pause() }
    }

    // An interruption cancels the resume so a phone call or Siri never restarts the audiobook on its own.
    private func endHold() {
        guard let hold else { return }
        self.hold = nil
        let playback = playback
        pendingRestore = Task {
            try? await configureSession {
                try AVAudioSession.sharedInstance().setCategory(hold.category, mode: hold.mode, policy: hold.policy, options: hold.options)
            }
            if hold.wasPlaying, !hold.interrupted, let id = hold.bookID,
               playback.currentBook?.stableId == id, !playback.isPlaying {
                playback.play()
            }
        }
    }

    private func configureSession(_ work: @escaping @Sendable () throws -> Void) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            AudioSessionQueue.perform(work) { failure in
                if let failure {
                    continuation.resume(throwing: failure)
                } else {
                    continuation.resume()
                }
            }
        }
    }
}
#endif
