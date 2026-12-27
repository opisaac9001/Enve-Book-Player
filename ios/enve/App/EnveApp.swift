import Logging
import StoryAlignCore
import SwiftUI

#if os(iOS)
import AppIntents
import BackgroundTasks
#endif

struct EnveApp: App {
    #if os(iOS)
    @UIApplicationDelegateAdaptor(CarPlayAppDelegate.self) var carPlayDelegate
    #endif

    @State private var profiles = ProfileSwitchCoordinator.shared
    @StateObject private var themeManager = ThemeManager.shared

    @Environment(\.scenePhase) private var scenePhase

    private static func disableCoreDataDebugLogging() {
        let keys = [
            "com.apple.CoreData.SQLDebug",
            "com.apple.CoreData.Logging.stderr",
            "com.apple.CoreData.ConcurrencyDebug",
            "com.apple.CoreData.MigrationDebug",
            "com.apple.CoreData.CloudKitDebug",
            "com.apple.CoreData.Debug",
        ]
        for key in keys {
            unsetenv(key)
            setenv(key, "0", 1)
            UserDefaults.standard.set(0, forKey: key)
        }
    }

    nonisolated static func removeAbandonedFiles(in directory: URL, before launch: Date) {
        let manager = FileManager.default
        let keys: Set<URLResourceKey> = [.isDirectoryKey, .isSymbolicLinkKey, .contentModificationDateKey]
        guard let items = try? manager.contentsOfDirectory(at: directory, includingPropertiesForKeys: Array(keys)) else { return }
        for item in items {
            let name = item.lastPathComponent
            let cover = name.hasPrefix("enve-cover-") && UUID(uuidString: String(name.dropFirst("enve-cover-".count))) != nil
            let model = name.hasPrefix("onnxruntime-") && ["mlmodel", "mlmodelc"].contains(item.pathExtension)
            guard cover || model,
                  let values = try? item.resourceValues(forKeys: keys),
                  values.isSymbolicLink == false,
                  values.isDirectory == (cover || item.pathExtension == "mlmodelc"),
                  let modified = values.contentModificationDate, modified < launch else { continue }
            try? manager.removeItem(at: item)
        }
    }

    init() {
        Self.disableCoreDataDebugLogging()
        let launch = Date()
        Task.detached(priority: .background) {
            _ = QuartzNetModelPackage.compiledModelDirectory
            Self.removeAbandonedFiles(in: FileManager.default.temporaryDirectory, before: launch)
        }

        StorageMigrationHelper.migrateIfNeeded()
        SyncMigrationManager.runIfNeeded()
        ReaderDataMigration.runIfNeeded()

        AppLogger.bootstrap()
        AppLogger.general.info("Enve source provenance: \(EnveProvenance.identifier)")


        #if os(iOS)
        BookCoverAction.handle = WidgetBookRouter.perform
        EnveAppShortcuts.updateAppShortcutParameters()
        #endif

        #if os(iOS)

        RuntimeDiagnosticsCollector.shared.start()
        #endif

        #if os(iOS)
        WebStoryBackgroundRefresh.register()
        #endif

        #if os(iOS) && !targetEnvironment(macCatalyst)
        if #available(iOS 26.0, *) {
            BGTaskScheduler.shared.register(forTaskWithIdentifier: "com.enve.enve.storyalign", using: .main) { task in
                guard let task = task as? BGContinuedProcessingTask else { return }
                let coordinator = ProfileSwitchCoordinator.shared
                let session = coordinator.activeSession
                guard !coordinator.isLocked, !session.isRetired else {
                    task.setTaskCompleted(success: false)
                    return
                }
                // Passage preparation claims the task only for the profile and pair that submitted it.
                if let passages = session.createdPassageAlignment, passages.claimsContinuedProcessing {
                    passages.handleContinuedProcessingTask(task)
                    return
                }
                guard session.isOwner else {
                    task.setTaskCompleted(success: false)
                    return
                }
                session.storyAlignService.handleContinuedProcessingTask(task)
            }
        }
        #endif
    }

    var body: some Scene {
        WindowGroup {
            Group {
                if profiles.isLocked {
                    ProfilePickerScreen()
                        .environment(profiles)
                        .environmentObject(themeManager)
                        .hearthRoot()
                } else {
                    let session = profiles.activeSession
                    AppRootView(profileSession: session)
                        .enveEnvironment(session: session)
                        #if os(iOS)
                        .onChange(of: scenePhase, initial: true) { _, phase in
                            if phase == .active && !session.isRetired {
                                session.engine.sources.webFollows.checkDueFollows()
                            } else if phase == .background {
                                session.engine.sources.webFollows.cancelChecks()
                                WebStoryBackgroundRefresh.schedule(for: session.engine.sources.webFollows)
                            }
                        }
                        .onDisappear { session.engine.sources.webFollows.cancelChecks() }
                        #endif
                        .id(ObjectIdentifier(session))
                }
            }
            .task(id: ObjectIdentifier(profiles.activeSession)) {
                HardcoverSyncService.shared.configurationChanged()
                guard !profiles.isLocked, !profiles.activeSession.isRetired else { return }
                let session = profiles.activeSession
                session.start()
                if session.isOwner { session.storyAlignService.loadPausedConversion() }
                await session.listeningStats.startTracking()
                await session.appCache.runMaintenance()
                guard !Task.isCancelled, !session.isRetired else { return }
                #if os(iOS)
                session.fileSharing.startWatching()
                session.fileSharing.scheduleRefresh(reason: "app-launch")
                session.activateSystemAccess()
                #endif
                if session.isOwner && PlatformRuntime.cloudKitEnabled {
                    await ServerConnectionCloudKitSync.shared.bootstrap()
                }
            }
            .onChange(of: profiles.isLocked) { _, locked in
                HardcoverSyncService.shared.configurationChanged()
                let session = profiles.activeSession
                // A queued unlock can arrive while the outgoing session retires; the destination starts itself.
                guard !locked, !session.isRetired else { return }
                session.start()
                session.activateSystemAccess()
            }
            .onChange(of: scenePhase) { _, phase in
                let session = profiles.activeSession
                if phase == .active {
                    HardcoverSyncService.shared.resume()
                    guard !profiles.isLocked, !session.isRetired else { return }
                    #if os(iOS)
                    session.createdPassageAlignment?.sceneDidBecomeActive()
                    session.fileSharing.startWatching()
                    session.fileSharing.scheduleRefresh(reason: "scene-active")
                    #endif
                } else if phase == .background {
                    #if os(iOS)
                    if session.isOwner { session.storyAlignService.sceneDidEnterBackground() }
                    session.createdPassageAlignment?.sceneDidEnterBackground()
                    #endif
                    profiles.onBackground()
                    #if os(iOS)
                    session.fileSharing.stopWatching()
                    #endif
                    session.appState.persistStartupCachesImmediately()
                    Task {
                        await session.playback.player.saveProgressOnBackground()
                        await session.listeningStats.endSession(uploadToServer: false)
                        await session.readingStats.endSession(uploadToServer: false)
                    }
                } else {
                    #if os(iOS)
                    session.fileSharing.stopWatching()
                    #endif
                }
            }
        }
        .enveCatalystCommands()
    }
}

private extension Scene {
    @SceneBuilder
    func enveCatalystCommands() -> some Scene {
        #if targetEnvironment(macCatalyst)
        commands { EnveCatalystCommands() }
        #else
        self
        #endif
    }
}

#if targetEnvironment(macCatalyst)
private struct EnveCatalystCommands: Commands {
    var body: some Commands {
        CommandMenu("Navigate") {
            ForEach(Array(HearthTab.allCases.enumerated()), id: \.element) { index, tab in
                Button(tab.title) {
                    NotificationCenter.default.post(
                        name: .enveCatalystSelectTab,
                        object: tab.rawValue
                    )
                }
                .keyboardShortcut(KeyEquivalent(Character(String(index + 1))), modifiers: .command)
            }
        }

        CommandGroup(replacing: .appSettings) {
            Button("Settings…") {
                NotificationCenter.default.post(name: .enveCatalystShowSettings, object: nil)
            }
            .keyboardShortcut(",", modifiers: .command)
        }
    }
}
#endif
