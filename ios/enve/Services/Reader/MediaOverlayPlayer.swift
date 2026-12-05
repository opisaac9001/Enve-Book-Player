import AVFoundation
import Combine
import Logging
import MediaPlayer
import QuartzCore
import UIKit

@MainActor
final class MediaOverlayPlayer: NSObject, ObservableObject {

    @Published var currentFragmentId: String?
    @Published private(set) var currentFragmentIdentity: String?
    @Published var isPlaying: Bool = false
    @Published var playbackRate: Double = 1.0
    @Published var skipSkippables: Bool = true

    var currentClipIndex: Int { currentClipIdx }
    var currentTime: TimeInterval { globalElapsed() }
    var totalDuration: TimeInterval { totalAudioDuration }
    var currentClipElapsedTime: TimeInterval? {
        guard clips.indices.contains(currentClipIdx),
            let timeline,
            timeline.clipTimings.indices.contains(currentClipIdx)
        else { return nil }
        let timing = timeline.clipTimings[currentClipIdx]
        return min(max(globalElapsed() - timing.audioStart, 0), max(0, clips[currentClipIdx].duration))
    }

    var syncOffset: TimeInterval = 0.0 {
        didSet { if oldValue != syncOffset { reinstallBoundaryObserver() } }
    }

    private var clips: [AudioOverlayClip] = []
    private var timeline: MediaOverlayTimeline?
    private var clipIndex: [String: Int] = [:]
    private var clipIndicesByFragment: [String: [Int]] = [:]
    private var audioDir: URL?
    private var currentClipIdx: Int = 0

    private var player: AVQueuePlayer?
    private var boundaryObserver: Any?
    private var periodicObserver: Any?
    private var displayTimer: Timer?
    private var currentItemObservation: NSKeyValueObservation?
    private var itemStatusObservation: NSKeyValueObservation?
    private var failedToEndObserver: NSObjectProtocol?

    private var audioFileGroups: [(audioSrc: String, startIdx: Int, endIdx: Int)] = []
    private var clipToGroupIdx: [Int] = []
    private var groupItems: [AVPlayerItem?] = []
    private var unavailableGroupAfterQueue: Int?
    private var itemToGroup: [ObjectIdentifier: Int] = [:]
    private var groupDurations: [Double] = []
    private var groupCumulativeStarts: [Double] = []
    private var totalAudioDuration: Double = 0
    private var lastNowPlayingPushAt: TimeInterval = 0
    private var lastFragmentPublishAt: TimeInterval = 0
    private var frozenElapsed: TimeInterval?
    private var pendingSeek: (id: UUID, audioTime: TimeInterval)?
    private var reachedEnd = false
    private var handledFailedItems: Set<ObjectIdentifier> = []
    private var playbackGeneration = 0
    private var observerGeneration = 0
    private var isStartPending = false

    var bookTitle: String?
    var bookAuthor: String?
    var bookCoverURL: URL?
    var bookContentIdentifier: String?

    private var backgroundTask: UIBackgroundTaskIdentifier = .invalid

    #if os(iOS)
    private var nowPlayingSession: MPNowPlayingSession?
    #endif

    private let defaults: UserDefaults
    private let playbackState: () -> PlaybackSnapshot

    init(defaults: UserDefaults = .standard, playbackState: @escaping () -> PlaybackSnapshot = { ActivePlayback.controller.snapshot }) {
        self.defaults = defaults
        self.playbackState = playbackState
        super.init()
    }

    private static let speedDefaultsKey = "readAloud.speed"
    private static let speedRange = 0.5...3.0
    private static let maxBoundaryObserverTimes = 160

    func load(clips: [AudioOverlayClip], timeline: MediaOverlayTimeline, audioDir: URL) {
        playbackGeneration &+= 1
        isStartPending = false
        isPlaying = false
        self.clips = clips
        self.timeline = timeline
        self.audioDir = audioDir
        self.clipIndicesByFragment = Dictionary(grouping: clips.enumerated(), by: { $0.element.fragmentId })
            .mapValues { $0.map(\.offset) }
        self.clipIndex = clipIndicesByFragment.compactMapValues(\.first)
        currentClipIdx = 0
        frozenElapsed = nil
        reachedEnd = false
        publishCurrentFragment(force: true)
        buildAudioFileGroups()
        buildQueue(startingAtGroup: 0)
    }

    func play(fromFragment fragmentId: String? = nil, atAudioTime audioTime: TimeInterval? = nil) {
        if let frag = fragmentId, let idx = bestClipIndex(for: frag, preferredHref: nil) {
            currentClipIdx = idx
        }
        loadPersistedSpeed()
        isPlaying = true
        reactivateNowPlayingSessionIfNeeded()
        NowPlayingCoordinator.shared.setActive(self)
        activateAudioSession { [weak self] in
            guard let self else { return }
            self.beginBackgroundTask()
            if let audioTime {
                self.seekToGlobalTime(audioTime)
            } else {
                self.startPlayback()
            }
            self.updateNowPlayingInfo()
        }
    }

    func pause() {
        playbackGeneration &+= 1
        isStartPending = false
        resyncClipFromPlayhead(forcePublish: true)
        player?.pause()
        isPlaying = false
        endBackgroundTask()
        updateNowPlayingInfo()
    }

    func resume() {
        if player == nil {
            if reachedEnd {
                currentClipIdx = 0
                frozenElapsed = nil
                reachedEnd = false
            }
            guard clips.indices.contains(currentClipIdx) else { return }
            buildQueue(startingAtGroup: clipToGroupIdx[currentClipIdx])
            seekToCurrentClip()
        }
        guard player != nil else { return }
        isPlaying = true
        reactivateNowPlayingSessionIfNeeded()
        NowPlayingCoordinator.shared.setActive(self)
        activateAudioSession { [weak self] in
            guard let self else { return }
            self.beginBackgroundTask()
            self.isPlaying = true
            self.applyRate()
            self.startDisplayObservers()
            self.updateNowPlayingInfo()
        }
    }

    func syncToPlayhead() {
        resyncClipFromPlayhead(forcePublish: true)
        reinstallBoundaryObserver()
        updateNowPlayingInfo()
    }

    func refreshPositionFromPlayhead() {
        resyncClipFromPlayhead(forcePublish: true)
    }

    func togglePlayPause() {
        if isPlaying { pause() } else { resume() }
    }

    func seekToFragment(_ fragmentId: String) {
        seekToFragment(fragmentId, preferredHref: nil)
    }

    func seekToFragment(_ fragmentId: String, preferredHref: String?) {
        guard let idx = bestClipIndex(for: fragmentId, preferredHref: preferredHref) else { return }
        currentClipIdx = idx
        prepareForManualSelection()
        if isPlaying {
            startPlayback()
        } else {
            seekToCurrentClip()
            publishCurrentFragment(force: true)
        }
    }

    func next() {
        guard currentClipIdx + 1 < clips.count else {
            completePlayback()
            return
        }
        currentClipIdx += 1
        guard advancePastSkippables() else {
            completePlayback()
            return
        }
        if isPlaying { startPlayback() } else { seekToCurrentClip(); publishCurrentFragment(force: true) }
    }

    func previous() {
        guard currentClipIdx > 0 else { return }
        currentClipIdx -= 1
        prepareForManualSelection()
        if isPlaying { startPlayback() } else { seekToCurrentClip(); publishCurrentFragment(force: true) }
    }

    func setSpeed(_ rate: Double) {
        // min/max propagate NaN when it is the first argument, so it must be rejected before clamping.
        guard rate.isFinite else { return }
        let clamped = min(max(rate, Self.speedRange.lowerBound), Self.speedRange.upperBound)
        playbackRate = clamped
        applyRate()
        defaults.set(clamped, forKey: Self.speedDefaultsKey)
        updateNowPlayingInfo()
    }

    func loadPersistedSpeed() {
        let stored = defaults.double(forKey: Self.speedDefaultsKey)
        guard Self.speedRange.contains(stored) else { return }
        playbackRate = stored
        applyRate()
    }

    func stop() {
        playbackGeneration &+= 1
        isStartPending = false
        frozenElapsed = globalElapsed()
        teardownObservers()
        player?.pause()
        clearNowPlayingSession()
        player = nil
        isPlaying = false
        endBackgroundTask()
        NowPlayingCoordinator.shared.resignIfActive(self)
        updateNowPlayingInfo()
    }

    func cleanup() {
        stop()
        NowPlayingCoordinator.shared.clearNowPlaying(if: self)
        clearNowPlayingSession()
        deactivateAudioSession()
        if let dir = audioDir {
            try? FileManager.default.removeItem(at: dir)
        }
        clips = []
        timeline = nil
        clipIndex = [:]
        clipIndicesByFragment = [:]
        audioDir = nil
        currentFragmentId = nil
        currentFragmentIdentity = nil
        audioFileGroups = []
        clipToGroupIdx = []
        groupItems = []
        itemToGroup = [:]
        groupDurations = []
        groupCumulativeStarts = []
        totalAudioDuration = 0
        lastNowPlayingPushAt = 0
        lastFragmentPublishAt = 0
        frozenElapsed = nil
        reachedEnd = false
        handledFailedItems = []
    }

    @discardableResult
    private func advancePastSkippables() -> Bool {
        guard skipSkippables else { return clips.indices.contains(currentClipIdx) }
        while currentClipIdx < clips.count,
            let role = clips[currentClipIdx].skippableRole, !role.isEmpty
        {
            currentClipIdx += 1
        }
        return clips.indices.contains(currentClipIdx)
    }

    private func bestClipIndex(for fragmentId: String, preferredHref: String?) -> Int? {
        guard let candidates = clipIndicesByFragment[fragmentId], !candidates.isEmpty else {
            return clipIndex[fragmentId]
        }
        if candidates.count == 1 {
            return candidates[0]
        }
        if let preferredHref, !preferredHref.isEmpty,
            let hrefMatch = candidates.first(where: { overlayHrefMatches(clips[$0].textHref, preferredHref) })
        {
            return hrefMatch
        }
        return candidates.min(by: { abs($0 - currentClipIdx) < abs($1 - currentClipIdx) }) ?? candidates[0]
    }

    private func overlayHrefMatches(_ smilHref: String, _ readiumHref: String) -> Bool {
        if smilHref == readiumHref { return true }

        let a = smilHref.hasPrefix("/") ? String(smilHref.dropFirst()) : smilHref
        let b = readiumHref.hasPrefix("/") ? String(readiumHref.dropFirst()) : readiumHref
        if a == b { return true }
        if a.hasSuffix(b) || b.hasSuffix(a) { return true }

        let fileA = (a as NSString).lastPathComponent
        let fileB = (b as NSString).lastPathComponent
        return fileA == fileB && !fileA.isEmpty
    }

    private func buildAudioFileGroups() {
        audioFileGroups = []
        clipToGroupIdx = Array(repeating: 0, count: clips.count)
        groupDurations = []
        groupCumulativeStarts = []
        totalAudioDuration = 0
        guard !clips.isEmpty else { return }

        var groupStart = 0
        var currentSrc = clips[0].audioSrc

        for i in 1..<clips.count {
            if clips[i].audioSrc != currentSrc {
                let groupIdx = audioFileGroups.count
                audioFileGroups.append((audioSrc: currentSrc, startIdx: groupStart, endIdx: i - 1))
                for j in groupStart...(i - 1) { clipToGroupIdx[j] = groupIdx }
                groupStart = i
                currentSrc = clips[i].audioSrc
            }
        }
        let groupIdx = audioFileGroups.count
        audioFileGroups.append((audioSrc: currentSrc, startIdx: groupStart, endIdx: clips.count - 1))
        for j in groupStart...(clips.count - 1) { clipToGroupIdx[j] = groupIdx }

        for group in audioFileGroups {
            groupCumulativeStarts.append(timeline?.audioStart(forAudioSource: group.audioSrc) ?? 0)
            groupDurations.append(timeline?.duration(forAudioSource: group.audioSrc) ?? 0)
        }
        totalAudioDuration = timeline?.totalAudioDuration ?? 0
    }

    private func buildQueue(startingAtGroup startingGroup: Int) {
        teardownObservers()
        player?.pause()
        clearNowPlayingSession()
        guard let audioDir, !audioFileGroups.isEmpty else {
            player = nil
            return
        }

        groupItems = Array(repeating: nil, count: audioFileGroups.count)
        itemToGroup = [:]
        handledFailedItems = []
        unavailableGroupAfterQueue = nil
        var items: [AVPlayerItem] = []

        for groupIdx in startingGroup..<audioFileGroups.count {
            let group = audioFileGroups[groupIdx]
            let fileURL = EPUB3SMILParser.localAudioURL(for: group.audioSrc, in: audioDir)
            guard FileManager.default.fileExists(atPath: fileURL.path) else {
                AppLogger.library.error(
                    "Audio file missing group=\(groupIdx) pathId=\(DiagnosticLogSanitizer.identifier(for: fileURL.standardizedFileURL.path)) sourceId=\(DiagnosticLogSanitizer.identifier(for: group.audioSrc))"
                )
                // End the queue at a gap so playback pauses there instead of silently jumping a chapter.
                guard items.isEmpty else {
                    unavailableGroupAfterQueue = groupIdx
                    break
                }
                continue
            }
            let item = AVPlayerItem(asset: AVURLAsset(url: fileURL))
            item.audioTimePitchAlgorithm = .timeDomain
            groupItems[groupIdx] = item
            itemToGroup[ObjectIdentifier(item)] = groupIdx
            items.append(item)
        }

        guard !items.isEmpty else {
            player = nil
            return
        }

        let queue = AVQueuePlayer(items: items)
        queue.actionAtItemEnd = .advance
        queue.automaticallyWaitsToMinimizeStalling = false
        player = queue
        observeCurrentItem()
        observeItemStatus()
        activateNowPlayingSession(for: queue)
    }

    private func activateNowPlayingSession(for player: AVPlayer) {
        #if os(iOS)
        if #available(iOS 16.0, *) {
            if nowPlayingSession?.players.contains(where: { $0 === player }) != true {
                let session = MPNowPlayingSession(players: [player])
                session.automaticallyPublishesNowPlayingInfo = false
                nowPlayingSession = session
            }
            if let session = nowPlayingSession {
                NowPlayingCoordinator.shared.setNowPlayingSession(session, for: self)
                session.becomeActiveIfPossible { _ in }
            }
        }
        #endif
    }

    private func reactivateNowPlayingSessionIfNeeded() {
        guard let player else { return }
        activateNowPlayingSession(for: player)
    }

    private func clearNowPlayingSession() {
        #if os(iOS)
        if #available(iOS 16.0, *) {
            NowPlayingCoordinator.shared.clearNowPlayingSession(if: self)
            nowPlayingSession = nil
        }
        #endif
    }

    private func startPlayback() {
        guard currentClipIdx < clips.count, audioDir != nil else {
            stop()
            return
        }
        let targetGroup = clipToGroupIdx[currentClipIdx]

        if currentGroupIndex() != targetGroup || player == nil {
            buildQueue(startingAtGroup: targetGroup)
        }
        guard player != nil else {
            advanceToNextGroup()
            return
        }
        frozenElapsed = nil
        reachedEnd = false

        publishCurrentFragment(force: true)
        seekToCurrentClip()
        isPlaying = true
        applyRate()
        startDisplayObservers()
    }

    private func seekToCurrentClip() {
        guard currentClipIdx < clips.count else { return }
        let group = clipToGroupIdx[currentClipIdx]
        if currentGroupIndex() != group {
            buildQueue(startingAtGroup: group)
        }
        let clip = clips[currentClipIdx]
        seekPlayer(to: clip.clipBegin, audioTime: groupCumulativeStarts[group] + clip.clipBegin)
    }

    private func seekPlayer(to fileTime: TimeInterval, audioTime: TimeInterval) {
        guard let player else { return }
        let id = UUID()
        pendingSeek = (id, audioTime)
        let time = CMTime(seconds: fileTime, preferredTimescale: 600)
        player.seek(to: time, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, pendingSeek?.id == id else { return }
                pendingSeek = nil
                resyncClipFromPlayhead(forcePublish: true)
                updateNowPlayingInfo()
            }
        }
    }

    private func currentGroupIndex() -> Int? {
        guard let item = player?.currentItem else { return nil }
        return itemToGroup[ObjectIdentifier(item)]
    }

    private func applyRate() {
        guard let player else { return }
        player.rate = isPlaying && !isStartPending ? Float(playbackRate) : 0
    }

    private func advanceToNextGroup() {
        guard currentClipIdx < clips.count else { stop(); return }
        let groupIdx = clipToGroupIdx[currentClipIdx]
        guard groupIdx + 1 < audioFileGroups.count else { stop(); return }
        currentClipIdx = audioFileGroups[groupIdx + 1].startIdx
        guard advancePastSkippables() else {
            completePlayback()
            return
        }
        if isPlaying { startPlayback() } else { seekToCurrentClip(); publishCurrentFragment(force: true) }
    }

    private func startDisplayObservers() {
        startDisplayTimer()
        startPeriodicObserver()
        reinstallBoundaryObserver()
    }

    private func startDisplayTimer() {
        guard displayTimer == nil else { return }
        let timer = Timer(timeInterval: 0.25, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, self.isPlaying else { return }
                self.resyncClipFromPlayhead()
                if CACurrentMediaTime() - self.lastNowPlayingPushAt >= 1.0 {
                    self.updateNowPlayingInfo()
                }
            }
        }
        displayTimer = timer
        RunLoop.main.add(timer, forMode: .common)
    }

    private func reinstallBoundaryObserver() {
        guard let player else { return }
        if let boundaryObserver {
            player.removeTimeObserver(boundaryObserver)
            self.boundaryObserver = nil
        }
        guard let groupIdx = currentGroupIndex() else { return }
        let group = audioFileGroups[groupIdx]
        let boundaries = Self.boundaryTimes(
            clips: clips,
            group: group.startIdx...group.endIdx,
            currentClipIndex: currentClipIdx,
            syncOffset: syncOffset,
            limit: Self.maxBoundaryObserverTimes
        )
        guard !boundaries.isEmpty else { return }

        boundaryObserver = player.addBoundaryTimeObserver(
            forTimes: boundaries.map { NSValue(time: CMTime(seconds: $0, preferredTimescale: 600)) },
            queue: .main
        ) { [weak self] in
            MainActor.assumeIsolated { self?.boundaryCrossed() }
        }
    }

    nonisolated static func boundaryTimes(
        clips: [AudioOverlayClip],
        group: ClosedRange<Int>,
        currentClipIndex: Int,
        syncOffset: TimeInterval,
        limit: Int
    ) -> [TimeInterval] {
        let first = group.contains(currentClipIndex) ? currentClipIndex + 1 : group.lowerBound
        guard limit > 0, first <= group.upperBound else { return [] }
        let last = min(group.upperBound, first + limit - 1)
        return (first...last).map { idx in
            // The clip before a group's first clip belongs to another audio file, so its end is not a time in this file.
            let start = idx > group.lowerBound ? clips[idx - 1].clipEnd : clips[idx].clipBegin
            return max(0, start - syncOffset)
        }
    }

    private func boundaryCrossed() {
        guard isPlaying else { return }
        resyncClipFromPlayhead(forcePublish: true)
    }

    private func publishCurrentFragment(force: Bool = false) {
        guard currentClipIdx >= 0, currentClipIdx < clips.count else { return }
        let clip = clips[currentClipIdx]
        let fragmentId = clip.fragmentId
        let identity = "\(clip.textHref)#\(fragmentId)#\(currentClipIdx)"
        guard force || identity != currentFragmentIdentity else { return }
        currentFragmentId = fragmentId
        currentFragmentIdentity = identity
        lastFragmentPublishAt = CACurrentMediaTime()
    }

    private func startPeriodicObserver() {
        guard let player, periodicObserver == nil else { return }
        let interval = CMTime(seconds: 0.15, preferredTimescale: 600)
        periodicObserver = player.addPeriodicTimeObserver(
            forInterval: interval,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                self.resyncClipFromPlayhead()
                if CACurrentMediaTime() - self.lastNowPlayingPushAt >= 1.0 {
                    self.updateNowPlayingInfo()
                }
            }
        }
    }

    private func resyncClipFromPlayhead(forcePublish: Bool = false) {
        guard pendingSeek == nil, let timeline else { return }
        let position = playheadPosition()
        guard var idx = timeline.clipIndex(atAudioTime: (position?.audioTime ?? globalElapsed()) + syncOffset) else { return }
        // Keep estimated timeline overflow inside the audio file that is still playing.
        if let position {
            let group = audioFileGroups[position.groupIndex]
            idx = min(max(idx, group.startIdx), group.endIdx)
        }
        if idx != currentClipIdx {
            currentClipIdx = idx
            guard advancePastSkippables() else {
                completePlayback()
                return
            }
            if currentClipIdx != idx {
                if isPlaying { startPlayback() } else { seekToCurrentClip() }
            }
            publishCurrentFragment(force: forcePublish)
        } else if forcePublish {
            publishCurrentFragment(force: true)
        }
    }

    private func observeCurrentItem() {
        let generation = observerGeneration
        currentItemObservation = player?.observe(\.currentItem, options: [.new]) { [weak self] _, _ in
            Task { @MainActor [weak self] in self?.currentItemChanged(generation: generation) }
        }
    }

    private func currentItemChanged(generation: Int) {
        guard generation == observerGeneration else { return }
        guard currentGroupIndex() != nil else {
            guard isPlaying else { return }
            if let unavailableGroupAfterQueue {
                pauseAtUnavailableGroup(unavailableGroupAfterQueue)
            } else {
                completePlayback()
            }
            return
        }
        resyncClipFromPlayhead(forcePublish: true)
        applyRate()
        reinstallBoundaryObserver()
        updateNowPlayingInfo()
    }

    private func observeItemStatus() {
        let generation = observerGeneration
        itemStatusObservation = player?.observe(\.currentItem?.status, options: [.new]) { [weak self] player, _ in
            guard player.currentItem?.status == .failed, let item = player.currentItem else { return }
            let itemIdentifier = ObjectIdentifier(item)
            let errorDescription = player.currentItem?.error?.localizedDescription ?? "unknown"
            Task { @MainActor [weak self] in
                AppLogger.library.error("Media overlay item failed: \(errorDescription)")
                self?.handleFailedItem(itemIdentifier, generation: generation)
            }
        }
        failedToEndObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemFailedToPlayToEndTime,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            guard let object = notification.object as AnyObject? else { return }
            let itemIdentifier = ObjectIdentifier(object)
            Task { @MainActor [weak self] in
                self?.handleFailedItem(itemIdentifier, generation: generation)
            }
        }
    }

    private func handleFailedItem(_ identifier: ObjectIdentifier, generation: Int) {
        // An identifier from a torn-down queue may match a newer item allocated at the same address.
        guard generation == observerGeneration,
            handledFailedItems.insert(identifier).inserted,
            let failedGroup = itemToGroup[identifier],
            failedGroup == currentGroupIndex()
        else { return }
        advanceToNextGroup()
    }

    private func teardownObservers() {
        observerGeneration &+= 1
        pendingSeek = nil
        if let boundaryObserver { player?.removeTimeObserver(boundaryObserver) }
        if let periodicObserver { player?.removeTimeObserver(periodicObserver) }
        boundaryObserver = nil
        periodicObserver = nil
        displayTimer?.invalidate()
        displayTimer = nil
        currentItemObservation?.invalidate()
        currentItemObservation = nil
        itemStatusObservation?.invalidate()
        itemStatusObservation = nil
        if let failedToEndObserver {
            NotificationCenter.default.removeObserver(failedToEndObserver)
        }
        failedToEndObserver = nil
    }

    private func activateAudioSession(then start: @escaping @MainActor @Sendable () -> Void) {
        #if os(iOS)
        playbackGeneration &+= 1
        let generation = playbackGeneration
        isStartPending = true
        AudioSessionQueue.perform {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback, mode: .spokenAudio, policy: .longFormAudio, options: [])
            try session.setActive(true)
        } completion: { [weak self] failure in
            guard let self, self.playbackGeneration == generation else { return }
            self.isStartPending = false
            if let failure {
                AppLogger.library.error("MediaOverlayPlayer: Failed to activate audio session: \(failure)")
            }
            start()
        }
        #else
        start()
        #endif
    }

    private func deactivateAudioSession() {
        #if os(iOS)
        guard !playbackState().isLoaded else { return }

        AudioSessionQueue.shared.async {
            do {
                try AVAudioSession.sharedInstance().setActive(false)
            } catch {
                AppLogger.library.error("MediaOverlayPlayer: Failed to deactivate audio session: \(error)")
            }
        }
        #endif
    }

    private func beginBackgroundTask() {
        #if os(iOS)
        guard backgroundTask == .invalid else { return }
        backgroundTask = UIApplication.shared.beginBackgroundTask { [weak self] in
            self?.endBackgroundTask()
        }
        #endif
    }

    private func endBackgroundTask() {
        #if os(iOS)
        guard backgroundTask != .invalid else { return }
        UIApplication.shared.endBackgroundTask(backgroundTask)
        backgroundTask = .invalid
        #endif
    }

    private func globalElapsed() -> Double {
        if let pendingSeek { return pendingSeek.audioTime }
        if let position = playheadPosition() { return position.audioTime }
        if let frozenElapsed { return frozenElapsed }
        if currentClipIdx < clips.count, !groupCumulativeStarts.isEmpty {
            let group = clipToGroupIdx[currentClipIdx]
            return groupCumulativeStarts[group] + clips[currentClipIdx].clipBegin
        }
        return 0
    }

    private func playheadPosition() -> (groupIndex: Int, audioTime: TimeInterval)? {
        // The queue can advance between reads, so the file offset and time must use the same item.
        guard let item = player?.currentItem,
            let group = itemToGroup[ObjectIdentifier(item)]
        else { return nil }
        let seconds = CMTimeGetSeconds(item.currentTime())
        let withinFile = seconds.isFinite && seconds > 0 ? seconds : 0
        let audioTime = groupCumulativeStarts[group] + withinFile
        frozenElapsed = audioTime
        return (group, audioTime)
    }

    // Resuming rebuilds the queue from this group, which continues with the next playable file.
    private func pauseAtUnavailableGroup(_ groupIdx: Int) {
        AppLogger.library.error("MediaOverlayPlayer: Paused before unavailable audio group=\(groupIdx)")
        currentClipIdx = audioFileGroups[groupIdx].startIdx
        stop()
        publishCurrentFragment(force: true)
    }

    private func completePlayback() {
        playbackGeneration &+= 1
        isStartPending = false
        frozenElapsed = totalAudioDuration
        reachedEnd = true
        currentClipIdx = max(clips.count - 1, 0)
        publishCurrentFragment(force: true)
        teardownObservers()
        player?.pause()
        clearNowPlayingSession()
        player = nil
        isPlaying = false
        endBackgroundTask()
        NowPlayingCoordinator.shared.resignIfActive(self)
        updateNowPlayingInfo()
    }

    private func prepareForManualSelection() {
        guard reachedEnd || player == nil else { return }
        reachedEnd = false
        frozenElapsed = nil
        guard clips.indices.contains(currentClipIdx) else { return }
        buildQueue(startingAtGroup: clipToGroupIdx[currentClipIdx])
        seekToCurrentClip()
    }

    private func seekToGlobalTime(_ seconds: Double) {
        guard !audioFileGroups.isEmpty else { return }
        let clamped = max(0, min(seconds, totalAudioDuration))
        var targetGroup = 0
        for i in 0..<groupCumulativeStarts.count {
            let end = groupCumulativeStarts[i] + groupDurations[i]
            if clamped < end { targetGroup = i; break }
            targetGroup = i
        }
        let within = clamped - groupCumulativeStarts[targetGroup]
        let group = audioFileGroups[targetGroup]
        var newIdx = group.startIdx
        for idx in group.startIdx...group.endIdx where within >= clips[idx].clipBegin {
            newIdx = idx
        }
        currentClipIdx = newIdx

        if currentGroupIndex() != targetGroup || player == nil {
            buildQueue(startingAtGroup: targetGroup)
        }
        seekPlayer(to: within, audioTime: clamped)
        publishCurrentFragment(force: true)
        if isPlaying {
            applyRate()
            startDisplayObservers()
        }
        updateNowPlayingInfo()
    }

    private func updateNowPlayingInfo() {
        let duration = totalAudioDuration > 0 ? totalAudioDuration : nil
        let elapsed = globalElapsed()
        NowPlayingCoordinator.shared.updateNowPlaying(
            NowPlayingInfo(
                title: bookTitle ?? "Read Aloud",
                artist: bookAuthor,
                albumTitle: bookAuthor,
                duration: duration,
                elapsed: elapsed,
                rate: isPlaying ? playbackRate : 0,
                defaultRate: 1.0,
                mediaType: .audio,
                contentIdentifier: bookContentIdentifier,
                serviceIdentifier: Bundle.main.bundleIdentifier ?? "com.enve.enve",
                playbackQueueIndex: 0,
                playbackQueueCount: 1,
                artworkURL: bookCoverURL
            )
        )
        lastNowPlayingPushAt = CACurrentMediaTime()
    }
}

extension MediaOverlayPlayer: RemoteCommandTarget {
    func remotePlay() { resume() }
    func remotePause() { pause() }
    func remoteToggle() { togglePlayPause() }
    func remoteNext() { next() }
    func remotePrevious() { previous() }
    func remoteSkipForward(by seconds: TimeInterval?) {
        seekToGlobalTime(globalElapsed() + (seconds ?? remoteSkipForwardInterval))
    }
    func remoteSkipBackward(by seconds: TimeInterval?) {
        seekToGlobalTime(globalElapsed() - (seconds ?? remoteSkipBackwardInterval))
    }
    func remoteSeek(to positionTime: TimeInterval) {
        seekToGlobalTime(positionTime)
    }
}
