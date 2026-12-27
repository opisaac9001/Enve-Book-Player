import AVFoundation
import Combine
import Foundation
import Logging
import MediaPlayer
@preconcurrency import ReadiumNavigator
@preconcurrency import ReadiumShared
import UIKit

#if !targetEnvironment(macCatalyst)
import ActivityKit
#endif

#if !targetEnvironment(macCatalyst)
private nonisolated struct EbookTTSActivityHandle: @unchecked Sendable {
    let activity: Activity<BookTTSActivityAttributes>
}
#endif

// Enve owns the session across synthesizer replacements. Readium's default manager activates it again on the main actor.
private nonisolated struct AppManagedSpeechSession: ReadiumShared.AudioSessionManaging {
    func start(with user: ReadiumShared.AudioSessionUser, isPlaying: Bool) {}
    func end(for user: ReadiumShared.AudioSessionUser) {}
    func user(_ user: ReadiumShared.AudioSessionUser, didChangePlaying isPlaying: Bool) {}
}

@preconcurrency @MainActor
final class EbookTTSService: NSObject, ObservableObject {
    private static let rateDefaultsKey = "ebookTTS.rate"
    private static let voiceDefaultsKey = "ebookTTS.voiceIdentifier"
    private static let languageDefaultsKey = "ebookTTS.languageIdentifier"
    private static let engineDefaultsKey = "ebookTTS.engine"
    private static let phononVoiceDefaultsKey = "ebookTTS.phononVoice"
    private static let kokoroVoiceDefaultsKey = "ebookTTS.kokoroVoice"
    private static let enhancedVoiceDefaultsKey = "ebookTTS.enhancedVoice"

    @Published var isPlaying = false
    @Published var isPaused = false
    @Published var currentUtteranceText: String = ""
    @Published private var storedRate: Float
    var rate: Float {
        get { storedRate }
        set {
            guard let validated = Self.validatedRate(newValue), validated != storedRate else { return }
            storedRate = validated
            scheduleRateCommit()
        }
    }
    @Published var selectedVoiceIdentifier: String?
    @Published var preferredLanguageIdentifier: String?
    @Published var highlightLocator: Locator?
    private(set) var narrationAnchor: Locator?
    @Published private(set) var followLocator: Locator?
    @Published private(set) var engineChoice: EbookTTSEngineChoice = .apple
    @Published private(set) var speechError: String?
    @Published private(set) var phononVoice: PhononVoice = .hugh
    @Published private(set) var kokoroVoice: KokoroTTSVoice = .heart
    @Published private(set) var enhancedVoice: EnhancedTTSVoice = .m1
    @Published private(set) var speechCues = SpeechCues()
    private static let speechCuesKey = "ebookTTS.speechCues"
    @Published private(set) var speechPreferences: EbookTTSSpeechPreferences
    @Published private(set) var sleepTimer: EbookTTSSleepTimer?

    let models: NarratorModelStore
    private(set) var synthesizer: PublicationSpeechSynthesizer?
    private var publication: Publication?
    private var appleEngine: AnchoredAVTTSEngine?
    private var enginePreparationTask: Task<Void, Never>?
    private var kokoroEngine: KokoroTTSEngine?
    private var requestedEngine: EbookTTSEngineChoice?
    private var pocketEngine: PocketTTSEngine?
    private var phononEngine: PhononTTSEngine?
    private var supertonicEngine: SupertonicTTSEngine?
    private let startAnchor = EbookTTSStartAnchor()
    var pronunciations: ReaderPronunciations? {
        get { startAnchor.pronunciations }
        set { startAnchor.pronunciations = newValue }
    }
    private var playbackGeneration = 0
    private var interruptedGeneration: Int?
    private var sessionObservers = Set<AnyCancellable>()
    private var needsInitialStart = false
    private var pendingStartLocator: Locator?
    private var paragraphPrewarmTask: Task<Void, Never>?
    private var prewarmedUtterance: PublicationSpeechSynthesizer.Utterance?
    private var spokenParagraph: (key: String, href: String)?
    private var nowPlayingTitle: String?
    private var nowPlayingAuthor: String?
    private var nowPlayingArtworkURL: URL?
    private var nowPlayingContentIdentifier: String?
    private var rateCommitTask: Task<Void, Never>?
    private var cachedVoices: [TTSVoice]?
    private var voicesChangeObserver: AnyCancellable?
    #if !targetEnvironment(macCatalyst)
    private var liveActivity: EbookTTSActivityHandle?
    #endif
    private let userDefaults: UserDefaults

    var availableVoices: [TTSVoice] {
        if let cachedVoices { return cachedVoices }
        let voices = RateAwareAVTTSEngineDelegate.supportedVoices()
        cachedVoices = voices
        return voices
    }

    var availableLanguages: [Language] {
        let languages: [Language]
        switch engineChoice {
        case .apple:
            languages = availableVoices.map { $0.language.removingRegion() }
        case .kokoro, .pocket, .phonon:
            languages = [Language(code: .bcp47("en"))]
        case .supertonic3:
            languages = EnhancedTTSVoice.supportedLanguageCodes.map {
                Language(code: .bcp47($0))
            }
        }
        return Array(Set(languages))
            .sorted { $0.localizedDescription() < $1.localizedDescription() }
    }

    var currentVoiceDisplayName: String {
        switch engineChoice {
        case .kokoro:
            return "Kokoro · \(kokoroVoice.displayName)"
        case .pocket:
            return "Pocket TTS · Alba"
        case .phonon:
            return "Phonon · \(phononVoice.rawValue)"
        case .supertonic3:
            return "Supertonic 3 · \(enhancedVoice.rawValue)"
        case .apple:
            break
        }
        if let id = selectedVoiceIdentifier,
            let voice = voiceWithIdentifier(id)
        {
            return voice.name
        }
        if let voice = recommendedVoice() {
            return "Automatic: \(voice.name)"
        }
        return "Automatic"
    }

    var currentLanguageDisplayName: String {
        preferredLanguage?.localizedDescription()
            ?? bookLanguageDisplayName
    }

    var bookLanguageDisplayName: String {
        publication?.metadata.language?.localizedDescription()
            ?? "Book Language"
    }

    var narrationLanguageCode: String {
        (preferredLanguage ?? publication?.metadata.language ?? .current).removingRegion().code.bcp47.lowercased()
    }

    init(userDefaults: UserDefaults = .standard, models: NarratorModelStore = .shared) {
        self.userDefaults = userDefaults
        self.models = models
        let savedRate = (userDefaults.object(forKey: Self.rateDefaultsKey) as? Double).map(Float.init)
        _storedRate = Published(initialValue: savedRate.flatMap(Self.validatedRate) ?? 1.0)
        let preferences = EbookTTSSpeechPreferences.load(from: userDefaults)
        _speechPreferences = Published(initialValue: preferences)
        NeuralTTSAudioPlayer.speechPreferences = preferences
        super.init()
        if let data = userDefaults.data(forKey: Self.speechCuesKey),
           let saved = try? JSONDecoder().decode(SpeechCues.self, from: data) {
            speechCues = saved.validated
            startAnchor.cueReader.settings = speechCues
        }

        voicesChangeObserver = NotificationCenter.default
            .publisher(for: AVSpeechSynthesizer.availableVoicesDidChangeNotification)
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in self?.cachedVoices = nil }
        NotificationCenter.default.publisher(for: AVAudioSession.interruptionNotification)
            .receive(on: RunLoop.main)
            .sink { [weak self] in self?.handleInterruption($0) }
            .store(in: &sessionObservers)
        NotificationCenter.default.publisher(for: UIApplication.didEnterBackgroundNotification)
            .sink { [weak self] _ in
                guard let self, !self.isPlaying else { return }
                self.deactivateAudioSession()
            }
            .store(in: &sessionObservers)
        selectedVoiceIdentifier = userDefaults.string(forKey: Self.voiceDefaultsKey)
        preferredLanguageIdentifier = userDefaults.string(forKey: Self.languageDefaultsKey)
        kokoroVoice =
            userDefaults.string(forKey: Self.kokoroVoiceDefaultsKey)
            .flatMap(KokoroTTSVoice.init(rawValue:))
            ?? .heart
        enhancedVoice =
            userDefaults.string(forKey: Self.enhancedVoiceDefaultsKey)
            .flatMap(EnhancedTTSVoice.init(rawValue:))
            ?? .m1
        phononVoice = userDefaults.string(forKey: Self.phononVoiceDefaultsKey)
            .flatMap(PhononVoice.init(rawValue:)) ?? .hugh
        let savedEngine =
            userDefaults.string(forKey: Self.engineDefaultsKey)
            .flatMap(EbookTTSEngineChoice.init(rawValue:))
            ?? .apple
        engineChoice = models.isReady(savedEngine) ? savedEngine : .apple
        storedRate = self.savedRate(for: engineChoice)
        // Retain the choice while the updated model package still needs downloading.
        if let storedEngine = userDefaults.string(forKey: Self.engineDefaultsKey),
            storedEngine != engineChoice.rawValue,
            savedEngine != .kokoro
        {
            userDefaults.set(engineChoice.rawValue, forKey: Self.engineDefaultsKey)
        }
        sanitizePersistedPreferences()
        models.register(self, using: [engineChoice]) { [weak self] event in
            self?.handle(event)
        }
    }

    func configure(
        with publication: Publication,
        title: String? = nil,
        author: String? = nil,
        artworkURL: URL? = nil,
        contentIdentifier: String? = nil
    ) {
        self.publication = publication
        startAnchor.cueReader.reset()
        startAnchor.cueReader.publication = publication
        nowPlayingTitle = title
        nowPlayingAuthor = author
        nowPlayingArtworkURL = artworkURL
        nowPlayingContentIdentifier = contentIdentifier

        guard PublicationSpeechSynthesizer.canSpeak(publication: publication) else {
            AppLogger.network.error("Publication cannot be synthesized")
            return
        }

        prepareEngine(engineChoice)
        rebuildSynthesizer(resumeFrom: nil, shouldResume: false, shouldPauseAfterResume: false)
    }

    func startSpeaking(from locator: Locator? = nil) {
        speechError = nil
        if synthesizer == nil, publication != nil {
            rebuildSynthesizer(resumeFrom: nil, shouldResume: false, shouldPauseAfterResume: false)
        }
        guard synthesizer != nil else { return }
        NowPlayingCoordinator.shared.setActive(self)
        startAnchor.prepare(fragment: locator?.text.highlight)
        needsInitialStart = true
        pendingStartLocator = locator
        isPlaying = true
        isPaused = false
        activateAudioSession { [weak self] in
            guard let self, let synth = self.synthesizer else { return }
            synth.start(from: locator)
            self.isPlaying = true
            self.isPaused = false
            self.updateNowPlayingInfo()
            self.updateLiveActivity()
        }
    }

    func pause() {
        cancelPendingStart()
        synthesizer?.pause()
        paragraphPrewarmTask?.cancel()
        prewarmedUtterance = nil
        isPaused = true
        isPlaying = false
        if UIApplication.shared.applicationState == .background { deactivateAudioSession() }
        updateNowPlayingInfo()
        updateLiveActivity()
    }

    func resume() {
        speechError = nil
        guard let synthesizer else { return }
        if needsInitialStart || synthesizer.state == .stopped {
            startSpeaking(from: pendingStartLocator ?? highlightLocator)
            return
        }
        isPlaying = true
        isPaused = false
        NowPlayingCoordinator.shared.setActive(self)
        activateAudioSession { [weak self] in
            guard let self else { return }
            self.synthesizer?.resume()
            self.isPaused = false
            self.isPlaying = true
            self.updateNowPlayingInfo()
            self.updateLiveActivity()
        }
    }

    func stop() {
        speechError = nil
        cancelPendingStart()
        needsInitialStart = false
        pendingStartLocator = nil
        synthesizer?.stop()
        paragraphPrewarmTask?.cancel()
        prewarmedUtterance = nil
        isPlaying = false
        isPaused = false
        currentUtteranceText = ""
        highlightLocator = nil
        followLocator = nil
        spokenParagraph = nil
        narrationAnchor = nil
        sleepTimer = nil
        resignAudioSession()
        NowPlayingCoordinator.shared.clearNowPlaying(if: self)
        endLiveActivity()
    }

    func setSleepTimer(_ mode: EbookTTSSleepTimer.Mode?) {
        sleepTimer = mode.map {
            EbookTTSSleepTimer(mode: $0, currentHref: spokenParagraph?.href, currentParagraphKey: spokenParagraph?.key)
        }
    }

    private func sleepTimerPauses(before utterance: PublicationSpeechSynthesizer.Utterance) -> Bool {
        let href = utterance.locator.href.string
        let key = "\(href)|\(utterance.text)"
        guard key != spokenParagraph?.key else { return false }
        spokenParagraph = (key, href)
        guard var timer = sleepTimer else { return false }
        let shouldPause = timer.shouldPause(beforeParagraph: key, in: href)
        sleepTimer = shouldPause ? nil : timer
        return shouldPause
    }

    var narrationSettings: ReaderNarrationSettings {
        ReaderNarrationSettings(
            engine: engineChoice.rawValue,
            rate: rate,
            appleVoiceIdentifier: selectedVoiceIdentifier,
            languageIdentifier: preferredLanguageIdentifier,
            kokoroVoice: kokoroVoice.rawValue,
            enhancedVoice: enhancedVoice.rawValue,
            phononVoice: phononVoice.rawValue,
            speech: speechPreferences
        )
    }

    @discardableResult
    func applyNarrationSettings(_ settings: ReaderNarrationSettings) -> Bool {
        setSpeechPreferences(settings.speech)
        let engine = EbookTTSEngineChoice(rawValue: settings.engine) ?? .apple
        var needsRebuild = false
        if let voice = KokoroTTSVoice(rawValue: settings.kokoroVoice), voice != kokoroVoice {
            kokoroVoice = voice
            userDefaults.set(voice.rawValue, forKey: Self.kokoroVoiceDefaultsKey)
            needsRebuild = needsRebuild || engineChoice == .kokoro
        }
        if let voice = EnhancedTTSVoice(rawValue: settings.enhancedVoice), voice != enhancedVoice {
            enhancedVoice = voice
            userDefaults.set(voice.rawValue, forKey: Self.enhancedVoiceDefaultsKey)
            needsRebuild = needsRebuild || engineChoice == .supertonic3
        }
        if let voice = PhononVoice(rawValue: settings.phononVoice), voice != phononVoice {
            phononVoice = voice
            userDefaults.set(voice.rawValue, forKey: Self.phononVoiceDefaultsKey)
            needsRebuild = needsRebuild || engineChoice == .phonon
        }
        let appleVoice = normalizedVoiceIdentifier(settings.appleVoiceIdentifier)
        let language = normalizedLanguageIdentifier(settings.languageIdentifier)
        if appleVoice != selectedVoiceIdentifier || language != preferredLanguageIdentifier {
            selectedVoiceIdentifier = appleVoice
            preferredLanguageIdentifier = language
            persistPreferences()
            needsRebuild = true
        }

        let pace = Self.validatedRate(settings.rate) ?? 1
        let engineInstalled = engine == .apple || models.isReady(engine)
        if engineInstalled, engine != engineChoice {
            setEngineChoice(engine)
        } else if needsRebuild {
            rebuildPreservingPlayback()
        }
        if engineChoice == engine {
            storedRate = pace
            commitRate()
            return true
        }
        userDefaults.set(Double(pace), forKey: Self.rateKey(for: engine))
        return false
    }

    func togglePlayPause() {
        if isPlaying {
            pause()
        } else if isPaused {
            resume()
        }
    }

    func nextParagraph() {
        synthesizer?.next()
    }

    func previousParagraph() {
        startAnchor.cueReader.previous = nil
        synthesizer?.previous()
    }

    func setRate(_ newRate: Float) {
        rate = newRate
        commitRate()
    }

    func commitRate() {
        rateCommitTask?.cancel()
        rateCommitTask = nil
        appleEngine?.currentRate = rate
        kokoroEngine?.currentRate = rate
        supertonicEngine?.currentRate = rate
        pocketEngine?.currentRate = rate
        phononEngine?.currentRate = rate
        let key = Self.rateKey(for: engineChoice)
        guard userDefaults.object(forKey: key) as? Double != Double(rate) else { return }
        userDefaults.set(Double(rate), forKey: key)
        updateNowPlayingInfo()
    }

    // Apple voices keep the original key; other engines start from it until given their own pace.
    private static func rateKey(for engine: EbookTTSEngineChoice) -> String {
        engine == .apple ? rateDefaultsKey : "\(rateDefaultsKey).\(engine.rawValue)"
    }

    private func savedRate(for engine: EbookTTSEngineChoice) -> Float {
        let stored = userDefaults.object(forKey: Self.rateKey(for: engine)) as? Double
            ?? userDefaults.object(forKey: Self.rateDefaultsKey) as? Double
        return stored.map(Float.init).flatMap(Self.validatedRate) ?? 1
    }

    func setSpeechCues(_ value: SpeechCues) {
        let cues = value.validated
        guard cues != speechCues else { return }
        speechCues = cues
        startAnchor.cueReader.settings = cues
        if !cues.active { startAnchor.cueReader.reset() }
        userDefaults.set(try? JSONEncoder().encode(cues), forKey: Self.speechCuesKey)
    }

    func setSpeechPreferences(_ preferences: EbookTTSSpeechPreferences) {
        let validated = preferences.validated
        guard validated != speechPreferences else { return }
        speechPreferences = validated
        validated.save(to: userDefaults)
        appleEngine?.speechPreferences = validated
        NeuralTTSAudioPlayer.speechPreferences = validated
    }

    func pronunciationCandidates() async -> [ProperNameCandidate] {
        guard let iterator = publication?.content()?.iterator() else { return [] }
        var texts: [String] = []
        var length = 0
        while length < ProperNameDetector.characterBudget, !Task.isCancelled,
            let element = try? await iterator.next()
        {
            guard let text = (element as? TextualContentElement)?.text else { continue }
            texts.append(text)
            length += text.utf16.count
        }
        let collected = texts
        return await Task.detached(priority: .userInitiated) {
            ProperNameDetector.candidates(in: collected)
        }.value
    }

    private func scheduleRateCommit() {
        rateCommitTask?.cancel()
        rateCommitTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(250))
            guard !Task.isCancelled else { return }
            self?.commitRate()
        }
    }

    func setEngineChoice(_ choice: EbookTTSEngineChoice) {
        guard choice != .phonon || PhononTTSRuntime.isSupportedOnCurrentOS else { return }
        requestedEngine = choice
        if choice == .kokoro, !KokoroTTSRuntime.isSupportedOnCurrentOS {
            reportKokoroUnavailable()
            return
        }
        if choice != .apple, !models.isReady(choice) {
            downloadModel(for: choice)
            return
        }
        guard choice != engineChoice else {
            // Choosing the engine already in use still replaces a stored choice kept from a blocked system.
            userDefaults.set(choice.rawValue, forKey: Self.engineDefaultsKey)
            return
        }
        applyEngineChoice(choice)
    }

    /// Downloads through the shared store and switches this reader to the engine once it is installed.
    func downloadModel(for choice: EbookTTSEngineChoice) {
        guard choice != .phonon || PhononTTSRuntime.isSupportedOnCurrentOS else { return }
        guard choice != .apple else { return }
        requestedEngine = choice
        if choice == .kokoro, !KokoroTTSRuntime.isSupportedOnCurrentOS {
            reportKokoroUnavailable()
            return
        }
        models.download(choice)
    }

    private func reportKokoroUnavailable() {
        if models.state(for: .kokoro) == .ready {
            speechError = NeuralTTSError.unsupportedOS.localizedDescription
        } else {
            // The store records the unsupported-platform failure instead of downloading.
            models.download(.kokoro)
        }
    }

    func downloadState(for choice: EbookTTSEngineChoice) -> TTSModelDownloadState {
        models.state(for: choice)
    }

    private func handle(_ event: NarratorModelStore.Event) {
        switch event {
        case .installed(let choice):
            if requestedEngine == choice { applyEngineChoice(choice) }
        case .cancelled(let choice):
            if requestedEngine == choice { requestedEngine = nil }
        case .willRemove(let choice):
            if requestedEngine == choice { requestedEngine = nil }
            if engineChoice == choice { applyEngineChoice(.apple) }
        }
    }

    func setEnhancedVoice(_ voice: EnhancedTTSVoice) {
        guard voice != enhancedVoice else { return }
        enhancedVoice = voice
        userDefaults.set(voice.rawValue, forKey: Self.enhancedVoiceDefaultsKey)

        guard engineChoice == .supertonic3 else { return }
        rebuildPreservingPlayback()
    }

    func setPhononVoice(_ voice: PhononVoice) {
        guard voice != phononVoice else { return }
        phononVoice = voice
        userDefaults.set(voice.rawValue, forKey: Self.phononVoiceDefaultsKey)
        if engineChoice == .phonon { rebuildPreservingPlayback() }
    }

    func setKokoroVoice(_ voice: KokoroTTSVoice) {
        guard voice != kokoroVoice else { return }
        kokoroVoice = voice
        userDefaults.set(voice.rawValue, forKey: Self.kokoroVoiceDefaultsKey)

        guard engineChoice == .kokoro else { return }
        rebuildPreservingPlayback()
    }

    func setVoice(_ identifier: String?) {
        let normalized = normalizedVoiceIdentifier(identifier)
        guard normalized != selectedVoiceIdentifier else { return }

        let resumeLocator = pendingStartLocator ?? highlightLocator
        let shouldResume = isPlaying || isPaused
        let shouldPauseAfterResume = isPaused

        selectedVoiceIdentifier = normalized
        persistPreferences()

        if publication != nil {
            rebuildSynthesizer(
                resumeFrom: resumeLocator,
                shouldResume: shouldResume,
                shouldPauseAfterResume: shouldPauseAfterResume
            )
        }
    }

    func setPreferredLanguage(_ identifier: String?) {
        let normalized = normalizedLanguageIdentifier(identifier)
        guard normalized != preferredLanguageIdentifier else { return }

        let resumeLocator = pendingStartLocator ?? highlightLocator
        let shouldResume = isPlaying || isPaused
        let shouldPauseAfterResume = isPaused

        preferredLanguageIdentifier = normalized
        persistPreferences()

        if publication != nil {
            rebuildSynthesizer(
                resumeFrom: resumeLocator,
                shouldResume: shouldResume,
                shouldPauseAfterResume: shouldPauseAfterResume
            )
        }
    }

    func voiceWithIdentifier(_ identifier: String) -> TTSVoice? {
        availableVoices.first { $0.identifier == identifier }
    }

    func recommendedVoice(for language: Language? = nil) -> TTSVoice? {
        let target = language ?? preferredLanguage ?? publication?.metadata.language ?? .current
        let exactMatches = availableVoices.filterByLanguage(target)
        if let voice = exactMatches.sorted().first {
            return voice
        }
        let baseMatches = availableVoices.filterByLanguage(target.removingRegion())
        if let voice = baseMatches.sorted().first {
            return voice
        }
        return availableVoices.sorted().first
    }

    func tearDown() {
        enginePreparationTask = nil
        requestedEngine = nil
        models.use([], by: self)
        commitRate()
        cancelPendingStart()
        needsInitialStart = false
        pendingStartLocator = nil
        synthesizer?.delegate = nil
        synthesizer?.stop()
        paragraphPrewarmTask?.cancel()
        prewarmedUtterance = nil
        isPlaying = false
        isPaused = false
        currentUtteranceText = ""
        highlightLocator = nil
        followLocator = nil
        spokenParagraph = nil
        narrationAnchor = nil
        sleepTimer = nil
        synthesizer = nil
        appleEngine = nil
        kokoroEngine = nil
        pocketEngine = nil
        phononEngine = nil
        supertonicEngine = nil
        publication = nil
        nowPlayingTitle = nil
        nowPlayingAuthor = nil
        nowPlayingArtworkURL = nil
        nowPlayingContentIdentifier = nil
        resignAudioSession()
        NowPlayingCoordinator.shared.clearNowPlaying(if: self)
        endLiveActivity()
    }

    private var preferredLanguage: Language? {
        guard let preferredLanguageIdentifier, !preferredLanguageIdentifier.isEmpty else {
            return nil
        }
        return Language(code: .bcp47(preferredLanguageIdentifier))
    }

    static let rateRange: ClosedRange<Float> = 0.5...3.0

    private static func validatedRate(_ rate: Float) -> Float? {
        guard rate.isFinite else { return nil }
        return min(max(rate, rateRange.lowerBound), rateRange.upperBound)
    }

    private func activateAudioSession(then start: @escaping @MainActor @Sendable () -> Void) {
        playbackGeneration &+= 1
        let generation = playbackGeneration
        AudioSessionQueue.perform {
            let session = AVAudioSession.sharedInstance()
            do {
                try session.setCategory(.playback, mode: .spokenAudio, policy: .longFormAudio, options: [])
                try session.setActive(true)
            } catch {
                try session.setCategory(.playback, mode: .spokenAudio)
                try session.setActive(true)
            }
        } completion: { [weak self] failure in
            guard let self, self.playbackGeneration == generation else { return }
            if let failure {
                AppLogger.library.error("Ebook narration audio session failed: \(failure)")
            }
            start()
        }
    }

    private func handleInterruption(_ notification: Notification) {
        guard let value = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
              let type = AVAudioSession.InterruptionType(rawValue: value) else { return }
        switch type {
        case .began:
            guard isPlaying, NowPlayingCoordinator.shared.isActive(self) else { return }
            pause()
            interruptedGeneration = playbackGeneration
        case .ended:
            defer { interruptedGeneration = nil }
            let options = notification.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
            guard interruptedGeneration == playbackGeneration, isPaused,
                  NowPlayingCoordinator.shared.isActive(self),
                  AVAudioSession.InterruptionOptions(rawValue: options).contains(.shouldResume) else { return }
            resume()
        @unknown default:
            break
        }
    }

    private func deactivateAudioSession() {
        guard NowPlayingCoordinator.shared.isActive(self) else { return }
        AudioSessionQueue.shared.async {
            do {
                try AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            } catch {
                AppLogger.library.error("Ebook narration session deactivation failed: \(error)")
            }
        }
    }

    private func resignAudioSession() {
        deactivateAudioSession()
        NowPlayingCoordinator.shared.resignIfActive(self)
    }

    private func cancelPendingStart() {
        playbackGeneration &+= 1
    }

    private func updateNowPlayingInfo() {
        guard let publication, isPlaying || isPaused else { return }
        let authors = publication.metadata.authors.map(\.name).joined(separator: ", ")
        NowPlayingCoordinator.shared.updateNowPlaying(
            NowPlayingInfo(
                title: nowPlayingTitle ?? publication.metadata.title ?? "Read Aloud",
                artist: nowPlayingAuthor ?? (authors.isEmpty ? nil : authors),
                rate: isPlaying ? Double(rate) : 0,
                defaultRate: 1,
                mediaType: .audio,
                contentIdentifier: nowPlayingContentIdentifier,
                serviceIdentifier: Bundle.main.bundleIdentifier ?? "com.enve.enve",
                artworkURL: nowPlayingArtworkURL
            )
        )
    }

    private func updateLiveActivity() {
        #if !targetEnvironment(macCatalyst)
        let state = BookTTSActivityAttributes.ContentState(isPlaying: isPlaying)
        if let liveActivity {
            Task { await liveActivity.activity.update(ActivityContent(state: state, staleDate: nil)) }
            return
        }

        guard isPlaying, ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        let title = nowPlayingTitle ?? publication?.metadata.title ?? "Read Aloud"
        let authors = publication?.metadata.authors.map(\.name).joined(separator: ", ") ?? ""
        let author = nowPlayingAuthor ?? (authors.isEmpty ? "Enve Book Player" : authors)
        do {
            liveActivity = EbookTTSActivityHandle(
                activity: try Activity.request(
                    attributes: BookTTSActivityAttributes(title: title, author: author),
                    content: ActivityContent(state: state, staleDate: nil)
                )
            )
        } catch {
            AppLogger.library.error("Read aloud Live Activity failed: \(error)")
        }
        #endif
    }

    private func endLiveActivity() {
        #if !targetEnvironment(macCatalyst)
        guard let liveActivity else { return }
        self.liveActivity = nil
        let state = BookTTSActivityAttributes.ContentState(isPlaying: false)
        Task {
            await liveActivity.activity.end(
                ActivityContent(state: state, staleDate: nil),
                dismissalPolicy: .immediate
            )
        }
        #endif
    }

    private func normalizedVoiceIdentifier(_ identifier: String?) -> String? {
        guard let identifier, !identifier.isEmpty else { return nil }
        return availableVoices.contains(where: { $0.identifier == identifier }) ? identifier : nil
    }

    private func normalizedLanguageIdentifier(_ identifier: String?) -> String? {
        guard let identifier, !identifier.isEmpty else { return nil }
        let normalized = Language(code: .bcp47(identifier)).removingRegion().code.bcp47
        return availableLanguages.contains(where: { $0.code.bcp47 == normalized }) ? normalized : nil
    }

    private func effectiveVoiceIdentifier() -> String? {
        guard engineChoice == .apple else { return nil }
        if let selected = normalizedVoiceIdentifier(selectedVoiceIdentifier) {
            return selected
        }
        return recommendedVoice(for: preferredLanguage)?.identifier
    }

    private func persistPreferences() {
        userDefaults.set(selectedVoiceIdentifier, forKey: Self.voiceDefaultsKey)
        userDefaults.set(preferredLanguageIdentifier, forKey: Self.languageDefaultsKey)
    }

    private func applyEngineChoice(_ choice: EbookTTSEngineChoice) {
        commitRate()
        engineChoice = choice
        storedRate = savedRate(for: choice)
        speechError = nil
        userDefaults.set(choice.rawValue, forKey: Self.engineDefaultsKey)
        let normalizedLanguage = normalizedLanguageIdentifier(preferredLanguageIdentifier)
        if normalizedLanguage != preferredLanguageIdentifier {
            preferredLanguageIdentifier = normalizedLanguage
            persistPreferences()
        }
        prepareEngine(choice)
        rebuildPreservingPlayback()
    }

    /// Unloads runtimes no live reader or preview needs; the new engine speaks only after that memory is released.
    private func prepareEngine(_ choice: EbookTTSEngineChoice) {
        enginePreparationTask = models.use([choice], by: self)
    }

    private func rebuildPreservingPlayback() {
        guard publication != nil else { return }
        rebuildSynthesizer(
            resumeFrom: pendingStartLocator ?? highlightLocator,
            shouldResume: isPlaying || isPaused,
            shouldPauseAfterResume: isPaused
        )
    }

    private func sanitizePersistedPreferences() {
        let normalizedVoice = normalizedVoiceIdentifier(selectedVoiceIdentifier)
        let normalizedLanguage = normalizedLanguageIdentifier(preferredLanguageIdentifier)
        let didChange = normalizedVoice != selectedVoiceIdentifier || normalizedLanguage != preferredLanguageIdentifier
        selectedVoiceIdentifier = normalizedVoice
        preferredLanguageIdentifier = normalizedLanguage
        if didChange {
            persistPreferences()
        }
    }

    private func makeConfiguration() -> PublicationSpeechSynthesizer.Configuration {
        PublicationSpeechSynthesizer.Configuration(
            defaultLanguage: preferredLanguage,
            voiceIdentifier: effectiveVoiceIdentifier()
        )
    }

    private func rebuildSynthesizer(
        resumeFrom locator: Locator?,
        shouldResume: Bool,
        shouldPauseAfterResume: Bool
    ) {
        guard let publication else { return }

        cancelPendingStart()
        needsInitialStart = false
        pendingStartLocator = nil
        synthesizer?.delegate = nil
        synthesizer?.stop()
        paragraphPrewarmTask?.cancel()
        prewarmedUtterance = nil
        let config = makeConfiguration()
        speechError = nil
        appleEngine = nil
        kokoroEngine = nil
        supertonicEngine = nil
        pocketEngine = nil
        phononEngine = nil
        let prepared: any TTSEngine & Sendable
        switch engineChoice {
        case .apple:
            let engine = AnchoredAVTTSEngine(rate: rate, anchor: startAnchor)
            engine.speechPreferences = speechPreferences
            appleEngine = engine
            prepared = PreparedTTSEngine(engine: engine, preparation: enginePreparationTask)
        case .kokoro:
            let engine = KokoroTTSEngine(voice: kokoroVoice, rate: rate, startAnchor: startAnchor)
            kokoroEngine = engine
            prepared = PreparedTTSEngine(engine: engine, preparation: enginePreparationTask)
        case .supertonic3:
            let engine = SupertonicTTSEngine(voice: enhancedVoice, rate: rate, startAnchor: startAnchor)
            supertonicEngine = engine
            prepared = PreparedTTSEngine(engine: engine, preparation: enginePreparationTask)
        case .pocket:
            let engine = PocketTTSEngine(rate: rate, startAnchor: startAnchor)
            pocketEngine = engine
            prepared = PreparedTTSEngine(engine: engine, preparation: enginePreparationTask)
        case .phonon:
            let engine = PhononTTSEngine(voice: phononVoice, rate: rate, startAnchor: startAnchor)
            phononEngine = engine
            prepared = PreparedTTSEngine(engine: engine, preparation: enginePreparationTask)
        }
        synthesizer = PublicationSpeechSynthesizer(
            publication: publication, config: config,
            audioSession: AppManagedSpeechSession(),
            engineFactory: { @Sendable in prepared },
            tokenizerFactory: Self.paragraphTokenizerFactory, delegate: self
        )

        startAnchor.cueReader.synthesizer = synthesizer
        guard shouldResume else { return }
        if shouldPauseAfterResume {
            needsInitialStart = true
            pendingStartLocator = locator
            isPlaying = false
            isPaused = true
        } else {
            startSpeaking(from: locator)
        }
    }

    private static let paragraphTokenizerFactory: PublicationSpeechSynthesizer.TokenizerFactory = {
        defaultLanguage in
        makeTextContentTokenizer(
            defaultLanguage: defaultLanguage,
            contextSnippetLength: 50,
            textTokenizerFactory: { language in
                makeDefaultTextTokenizer(unit: .paragraph, language: language)
            }
        )
    }

    private func prewarmParagraphs(after locator: Locator) {
        paragraphPrewarmTask?.cancel()
        guard engineChoice != .apple, let publication else { return }

        let choice = engineChoice
        let kokoroVoice = self.kokoroVoice
        let phononVoice = self.phononVoice
        let enhancedVoice = self.enhancedVoice
        let speed = rate
        let preferredLanguage = self.preferredLanguage
        let bufferSize = speechPreferences.neuralBuffer
        paragraphPrewarmTask = Task {
            guard !Task.isCancelled,
                let iterator = publication.content(from: locator)?.iterator()
            else { return }

            let tokenizer = Self.paragraphTokenizerFactory(
                preferredLanguage ?? publication.metadata.language
            )
            var skippedCurrentParagraph = false
            var warmedParagraphs = 0

            while warmedParagraphs < bufferSize,
                !Task.isCancelled,
                let element = try? await iterator.next()
            {
                guard let pieces = try? tokenizer(element) else { continue }
                for piece in pieces {
                    let segments: [(String, Language?)]
                    if let text = piece as? TextContentElement {
                        segments = text.segments.map { ($0.text, $0.language) }
                    } else if let text = (piece as? TextualContentElement)?.text {
                        segments = [(text, piece.language)]
                    } else {
                        continue
                    }

                    for (text, declaredLanguage) in segments {
                        guard !Task.isCancelled else { return }
                        guard text.contains(where: { $0.isLetter || $0.isNumber }) else { continue }
                        if !skippedCurrentParagraph {
                            skippedCurrentParagraph = true
                            continue
                        }

                        let text = self.pronunciations?.matcher.apply(to: text).text ?? text
                        let language =
                            declaredLanguage
                            ?? preferredLanguage
                            ?? publication.metadata.language
                            ?? .current
                        let code =
                            language.code.bcp47
                            .lowercased()
                            .split(separator: "-")
                            .first
                            .map(String.init)
                            ?? "en"
                        do {
                            switch choice {
                            case .apple:
                                return
                            case .kokoro:
                                guard code == "en" else { continue }
                                _ = try await KokoroTTSRuntime.shared.synthesize(
                                    text: text,
                                    voice: kokoroVoice,
                                    speed: speed
                                )
                            case .pocket:
                                guard code == "en" else { continue }
                                _ = try await PocketTTSRuntime.shared.synthesize(text: text)
                            case .phonon:
                                guard code == "en" else { continue }
                                _ = try await PhononTTSRuntime.shared.synthesize(text: text, voice: phononVoice)
                            case .supertonic3:
                                guard EnhancedTTSVoice.supportedLanguageCodes.contains(code) else { continue }
                                _ = try await SupertonicTTSRuntime.shared.synthesize(
                                    text: text,
                                    language: code,
                                    voice: enhancedVoice,
                                    speed: speed
                                )
                            }
                        } catch {
                            return
                        }
                        warmedParagraphs += 1
                        if warmedParagraphs == bufferSize { return }
                    }
                }
            }
        }
    }
}

final class RateAwareAVTTSEngineDelegate: NSObject, AVTTSEngineDelegate, @unchecked Sendable {
    nonisolated(unsafe) var currentRate: Float

    init(initialRate: Float) {
        self.currentRate = initialRate
    }

    nonisolated static func supportedVoices() -> [TTSVoice] {
        AVTTSEngine().availableVoices.sorted()
    }

    private nonisolated var avRate: Float {
        let min = AVSpeechUtteranceMinimumSpeechRate
        let max = AVSpeechUtteranceMaximumSpeechRate
        let def = AVSpeechUtteranceDefaultSpeechRate

        if currentRate >= 1.0 {
            return def + (currentRate - 1.0) / 2.0 * (max - def)
        } else {
            return min + (currentRate - 0.5) / 0.5 * (def - min)
        }
    }

    nonisolated func avTTSEngine(_ engine: AVTTSEngine, didCreateUtterance utterance: AVSpeechUtterance) {
        utterance.rate = avRate
    }
}

extension EbookTTSService: PublicationSpeechSynthesizerDelegate {
    func publicationSpeechSynthesizer(
        _ synthesizer: PublicationSpeechSynthesizer,
        stateDidChange state: PublicationSpeechSynthesizer.State
    ) {
        guard synthesizer === self.synthesizer else { return }
        switch state {
        case .stopped:
            guard !needsInitialStart || !isPaused else { return }
            needsInitialStart = false
            pendingStartLocator = nil
            isPlaying = false
            isPaused = false
            currentUtteranceText = ""
            highlightLocator = nil
            followLocator = nil
            spokenParagraph = nil
            narrationAnchor = nil
            sleepTimer = nil
            paragraphPrewarmTask?.cancel()
            prewarmedUtterance = nil
            resignAudioSession()
            NowPlayingCoordinator.shared.clearNowPlaying(if: self)
            endLiveActivity()
        case .paused(let utterance):
            isPlaying = false
            isPaused = true
            currentUtteranceText = utterance.text
            followLocator = nil
            updateNowPlayingInfo()
            updateLiveActivity()
        case .playing(let utterance, let range):
            // Readium can finish loading a cancelled start after the user has paused.
            guard !needsInitialStart || !isPaused else {
                synthesizer.pause()
                return
            }
            narrationAnchor = Locator(href: utterance.locator.href, mediaType: utterance.locator.mediaType,
                                      locations: utterance.locator.locations, text: .init(highlight: utterance.text))
            if sleepTimerPauses(before: utterance) {
                pause()
                return
            }
            isPlaying = true
            isPaused = false
            currentUtteranceText = utterance.text
            if let range {
                needsInitialStart = false
                pendingStartLocator = nil
                highlightLocator = range
                followLocator = range
                if prewarmedUtterance != utterance {
                    prewarmedUtterance = utterance
                    prewarmParagraphs(after: utterance.locator)
                }
            } else {
                followLocator = nil
            }
            updateNowPlayingInfo()
            updateLiveActivity()
        }
    }

    func publicationSpeechSynthesizer(
        _ synthesizer: PublicationSpeechSynthesizer,
        utterance: PublicationSpeechSynthesizer.Utterance,
        didFailWithError error: PublicationSpeechSynthesizer.Error
    ) {
        guard synthesizer === self.synthesizer else { return }
        AppLogger.network.error("Error speaking: \(error)")
        if speechError == nil { speechError = error.localizedDescription }
        isPlaying = false
        isPaused = true
        paragraphPrewarmTask?.cancel()
        prewarmedUtterance = nil
        updateNowPlayingInfo()
        updateLiveActivity()
    }
}

extension EbookTTSService: RemoteCommandTarget {
    func remotePlay() {
        if isPaused { resume() }
    }

    func remotePause() { pause() }
    func remoteToggle() { togglePlayPause() }
    func remoteNext() { nextParagraph() }
    func remotePrevious() { previousParagraph() }
    func remoteSkipForward(by seconds: TimeInterval?) { nextParagraph() }
    func remoteSkipBackward(by seconds: TimeInterval?) { previousParagraph() }
    func remoteSeek(to positionTime: TimeInterval) {}
}
