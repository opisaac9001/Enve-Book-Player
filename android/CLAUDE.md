# Enve Book Player for Android

Enve uses Kotlin, Compose Material 3, Hilt, Room, Retrofit, OkHttp, Coil, Media3 (ExoPlayer), and Readium.

Keep Android changes inside the Android tree. Other platforms and shared tooling have their own instructions. All paths below are relative to the Android root.

Before editing, read `AGENTS.md` for protected files and `DEVELOPMENT.md` for setup, module boundaries, and verification. See `docs/README.md` for feature guides.

## Code standards

- Use idiomatic Kotlin and structured concurrency with `suspend`, `Flow`, and `StateFlow`. Hoist Compose state, use immutable state classes, and apply `remember` and `derivedStateOf` where appropriate.
- Keep prose comments, KDoc, and section banners out of Kotlin. Preserve compiler directives, tooling directives, and the required first-line `// AGENT-LOCKED` markers.
- Validate input at system boundaries. Rely on internal invariants and framework guarantees elsewhere.
- Prefer small edits to rewrites. Remove dead code. Do not add compatibility shims, placeholders, or incomplete implementations.
- Test UI changes on an Android device or emulator.

## Scope

- Keep changes within the request. Ask before expanding scope or touching unrelated APIs.
- Extract a helper or abstraction only when the change uses it in at least two places. Avoid feature flags and migration scaffolding when a direct change works.
- Limit cleanup to files you already need to edit. Remove redundant wrappers and unnecessary defensive branches, and clarify vague names.

## Agent-Locked Source

Before reading or changing a file whose first line is `// AGENT-LOCKED`, follow `AGENTS.md` exactly. The password belongs to the user and is stored only as a salted hash in the ignored local `.agent-lock` file.

- If no password is configured, ask the user to create one with `./scripts/agent-lock set`.
- If a password is configured, ask before inspecting or changing the protected source and verify it with `./scripts/agent-lock verify`.
- Never put the password in a command argument, file, log, commit, or response.
- Never remove or add a lock marker without explicit user approval.
- Treat this as an advisory stop sign for agents, not encryption or operating-system access control.

## Runtime constraints

- **Edge-to-edge insets.** `MainActivity.onCreate` calls `enableEdgeToEdge()` and `EnveApp`'s `Scaffold` zeroes `contentWindowInsets`. **Every top-level screen must apply `Modifier.statusBarsPadding()`** to the root scrollable, or content renders behind the status bar.
- **Room migrations.** `ReaderDatabase` uses explicit `Migration` objects — `fallbackToDestructiveMigrationOnDowngrade()` only. Schema changes require a new `Migration(N, N+1)` and a version bump. Never use unconditional `fallbackToDestructiveMigration` — annotations / highlights are user data.
- **ConnectionScope (multi-connection).** Per-coroutine connection context propagates via `ConnectionScope.asContextElement(connectionId)` — a `ThreadLocal` element. `AggregatorRepository.withConnectionContext` holds `connectionMutex` only for the volatile `applyConnection` write; the network block runs unprotected. Use a scope-aware resolver for every read in a connection-scoped block (`GrimmoryRepository.resolveScopedContext()`, `AudiobookshelfRepository.scopedServerUrlAndToken()`, `KomgaRepository.scopedServerUrl()`, `StorytellerRepository.scopedServerUrl()`). Direct calls to `prefs.getServerUrlSync()`, `getAccessTokenSync()`, or `getActiveBookSourceSync()` read the last connection set by `applyConnection`. When `HomeViewModel` and `LibraryViewModel` load in parallel, this can send a request to the wrong server. Follow the `ConnectionScope` lookup used by `AuthInterceptor` and `DynamicUrlInterceptor`.
- **Persisting UI state.** ViewModel state is in-memory only. Anything the user sets via the UI that should survive process death (sort order, filters, layout, theme, e-ink prefs) must be wired through `PreferencesManager` (DataStore) — read in `init`, write in every `set*` call.
- **Cover URLs and auth.** `resolveCoverUrl` does **not** append `?token=`. Coil shares the OkHttpClient, and `AuthInterceptor` adds the `Authorization` header. Baking tokens into URLs persists stale JWTs into the on-disk book index cache.
- **Audiobook duration & title.** `BookSummaryDto.durationMs` and `BookDetailDto.durationMs` both exist — Bookloore's audiobook duration lives on `/api/v1/audiobooks/{id}/info` (not the detail endpoint). Title for ambiguous audiobooks comes from `primaryFile.fileName`.
- **Logging.** Debug and release builds use `HttpLoggingInterceptor.Level.BASIC`; request URLs are sanitized and header values are not logged. Never log `Authorization` headers in release — they reach `adb logcat`.
- **CancellationException must propagate** in any fire-and-forget coroutine on a long-lived scope. `runCatching { ... }` and `catch (e: Exception)` both catch `CancellationException`, which breaks structured concurrency. Always rethrow it: `try { ... } catch (e: CancellationException) { throw e } catch (e: Exception) { ... }`. ViewModelScope launches are usually fine but the pattern is still preferred.

---

## Build & Run

Use Android Studio's bundled JDK or another JDK supported by the project's Android Gradle Plugin. Set `JAVA_HOME` only when your shell does not already resolve the correct JDK:
```bash
export JAVA_HOME="<path-to-supported-jdk>"
```

```bash
./gradlew :app:assembleDebug         # debug build
./gradlew :app:assembleRelease       # release (exercises R8 / ProGuard)
./gradlew :app:testDebugUnitTest     # unit tests
./gradlew :app:connectedDebugAndroidTest   # instrumented (Room migrations, Hilt wiring)
```

A clean release build is the authoritative test for ProGuard rule completeness. Missing keep rules surface as `Missing class` warnings during `minifyReleaseWithR8` and `ClassNotFoundException` at runtime.

Confirm a device or emulator is visible before installing:
```bash
adb devices
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am force-stop com.enve.app.debug
adb shell am start -n com.enve.app.debug/com.enve.app.MainActivity
adb logcat --pid=$(adb shell pidof com.enve.app.debug)
```
If more than one device is attached, add `-s <serial>` to scope `install`, `shell`, and `logcat` commands.

Check `adb logcat` after a cold start for `FATAL`, `IllegalStateException`, and Compose recomposition errors. Cold-start crashes from Hilt / Room are often suppressed by the OS dialog — only logcat shows them.

Verify both debug and release builds with zero errors and zero new warnings. Report the checks performed and any failures concisely.

---

## Architecture

Each provider registers its adapter and sync strategies through Hilt. Add new backends in their own Gradle modules and keep provider-specific branches out of `AggregatorRepository`, `SyncCoordinator`, and shared registries.

Use the same names as iOS for equivalent services and contracts, including `RecentlyPlayedSyncService`, `ProviderSyncStrategy`, and `SyncCoordinator`.

### Module layout

```
:core              Shared types, persistence (Room/DataStore/vault), network infra
                   (AuthInterceptor, DynamicUrlInterceptor, ConnectionScope), contracts
                   (ProviderAdapter, ProviderSyncStrategy), shared DTOs.
:engine-api        Pure interfaces — the facade contract the UI calls (LibraryFacade,
                   PlaybackFacade, PlayerSessionFacade, ReaderFacade, DownloadsFacade,
                   SyncFacade, SourcesFacade, PreferencesFacade, EinkFacade) + UI-state
                   DTOs. Depends on :core only. No implementations or Hilt modules.
:engine            Backend implementations under com.enve.app.*: data/ (repository, sync, paging,
                   offline, librarian, metadata, …), playback/ (Media3 + PlaybackService),
                   readium/, eink/, document/ (+ native MOBI cpp/), diagnostics/, di/,
                   Grimmory. Implements :engine-api. Depends on :core + :engine-api + every
                   provider module. Hosts the @AndroidEntryPoint services (class bodies);
                   their <service> registrations stay in the :app manifest.
:hearth-ui         Hearth UI: design system (design/) + Compose screens + @HiltViewModel
                   ViewModels. Gradle restricts dependencies to :core and :engine-api.
:audiobookshelf    ABS provider (api, dto, repo, adapter, auth, Hilt module)
:storyteller       Storyteller provider
:komga             Komga provider (incl. OAuth flow + password login)
:local             Local file provider
:plex              Plex provider (PIN OAuth + multi-server + Home users)
:bookorbit :silo   BookOrbit (OIDC) and Silo providers
:wear-protocol     Message + payload types shared by the phone and watch apps.
                   Depends on nothing but kotlinx.serialization.
:wear              Wear OS standalone audiobook player and phone remote (minSdk 30).
                   Its only project dependency is :wear-protocol — never :core or
                   :engine. Owns watch playback, downloads, storage, and provider access.
                   See docs/architecture/wear.md for current scope and release gates.
:app               Application shell: MainActivity, EnveApplication (@HiltAndroidApp), Hilt
                   aggregation, AndroidManifest (service registrations), splash,
                   WearCompanionService. Depends on everything except :wear.
                   Its ui/ files are login and Settings bridge tools, reader Activities,
                   and Android lifecycle integration code.
```

Each provider module owns its API, DTOs, repository, ProviderAdapter, and a single `<provider>/di/<Provider>Module.kt` that contributes the adapter + sync strategies to the shared multibinding sets. Provider modules depend only on `:core` — never on each other, `:engine`, or `:app`.

The UI in `:hearth-ui` depends only on `:core` and `:engine-api`. Use the playback facade to start playback or reading. Keep direct references to repositories, `AudioPlaybackManager`, `OfflineDownloadManager`, `ReadiumManager`, and `ConnectionScope` out of the UI.

Facade implementations live in `:engine` under `com.enve.app.hearth`. Hilt binds them through `@Binds` in `FacadeModule` when building `:app`. See `docs/architecture/engine-api.md` and `docs/architecture/module-boundaries.md`.

The Hearth shell, design system, home, library, player, detail, and settings features live in `:hearth-ui`. Readium, comic, and PDF readers remain Activity-based in `:app` because their engines require Android lifecycle integration. Source-management screens in `:hearth-ui` may bridge to the login and administration activities in `:app`, but new general-purpose UI must stay behind `:engine-api` facades. Check the current source and the `docs/architecture/` contracts before assuming a facade or screen exists.

### Hearth design system (`:hearth-ui/design/`)

Hearth shares its color values with the iOS `Hearth.swift`. Wrap screens in `HearthTheme(mode, accent, oledEnabled, eink)` and read tokens through `LocalHearth` or `Hearth`. Use `Hearth.palette`, `Hearth.Radius`, and `Hearth.Spacing` throughout. Do not hard-code colors or use `MaterialTheme` colors in Hearth screens.

- `HearthPalette` supports `ink`, `oled`, `paper`, and `eink`. The ember accent is `#F5921A`.
- Use `hearthDisplay(...)` or `HearthText` for serif text and `Overline` for section headers.
- Each component reads `Hearth.eink` for `suppressGradients`, `suppressAnimations`, `borderInsteadOfShadow`, `sharpCorners`, and `denseListLibrary`. The palette switches to black and white on monochrome displays.

### Plug-in contracts

Hilt collects implementations from provider modules into an injected set. Register new providers through `ProviderAdapter` and batch sync through `ProviderSyncStrategy`. Check these contracts before adding a singleton.

| Contract | Where (in `:core`) | Contributing modules | Purpose |
|---|---|---|---|
| `ProviderAdapter` | `data/provider/ProviderAdapter.kt` | Each `:<provider>/di/<Provider>Module.kt` | Per-backend data + sync API. Conformers: Grimmory, Audiobookshelf, Komga, Storyteller, Local, Plex. |
| `ProviderSyncStrategy` | `data/sync/ProviderSyncStrategy.kt` | Same | Per-provider batch sync (the recently-played / launch sweep). |
| `PasswordLogin` | `data/auth/PasswordLogin.kt` | Provider modules where extracted; `:app` only for app-owned / hidden providers | Username+password login conformers, keyed by `BookSource`. |
| `AuthHeaderStrategy` | `data/remote/AuthHeaderStrategy.kt` | Provider modules where extracted; `:app` only for app-owned / hidden providers | Per-provider request signing (`Bearer`, Basic, Plex headers/query, Storyteller cookie, etc.). |
| `TokenRefreshStrategy` | `data/remote/TokenRefreshStrategy.kt` | Providers that support token renewal / password fallback | Per-provider token refresh and re-login used by proactive refresh and OkHttp 401 retry. |
| `SyncCoordinator` | `engine`/`com.enve.app.data.sync.SyncCoordinator` | (consumes the registry; lives in `:engine` with AggregatorRepository) | Per-book pull-on-open + debounced push, conflict resolution, event stream. |

Introduce a plug-in contract only when a second implementation needs it. For a new contract, define the interface in `:core/data/<area>/`, add a Hilt `@Module` in each contributing provider module with `@Binds @IntoSet` for the conformer, and inject `Set<TheContract>` where you need it. Do not add a separate runtime registry.

### Focused stores / services (single-responsibility)

Backend implementations live in `:engine` under `com.enve.app.*`. The playback layer is split into single-responsibility services in `com.enve.app.playback`:
- `PlayerProgressService` — per-book position persistence
- `PlayerBookmarkService` — bookmarks
- `PlayerChapterService` — chapter resolution
- `PlayerSleepTimerService` — sleep timer
- `PlayerSessionService` — per-session lifecycle
- `PlaybackChapterStore` — chapter cache

Long-lived state belongs in focused storage:
- `CredentialVault` — EncryptedSharedPreferences for tokens (per-connection keys + scope-aware reads)
- `PreferencesManager` — DataStore for everything UI-persisted (sort order, filters, theme, e-ink prefs)
- `PendingProgressPushDao` — queue for retried progress pushes
- `BookCacheDao` — local SQLite cache (the source of truth for in-progress / recently-added)
- `ReaderAnnotationDao` — annotations / highlights
- `ConnectionRegistry` — multi-connection registry

Keep new state in a dedicated service or store. Do not add state fields to `AggregatorRepository`, `SyncCoordinator`, or provider repositories.

### Multi-connection isolation

`ConnectionScope` carries the connection ID through OkHttp's dispatcher using a `ThreadLocal` coroutine context element. Concurrent callers can use different connections, so all scoped reads must use the connection-aware resolvers described under Runtime constraints.

### Build notes

- Multi-module Gradle: `:core` + `:engine-api` + `:engine` + `:hearth-ui` + one per provider (`:audiobookshelf`, `:storyteller`, `:komga`, `:local`, `:plex`, `:bookorbit`, `:silo`) + `:wear-protocol` + `:wear` + `:app`.
- Hilt + KSP are configured in every code module. KSP runs per-module; Hilt aggregation happens at `:app` build time (`@HiltAndroidApp EnveApplication`). `@AndroidEntryPoint` services live in `:engine`; their `<service>` entries + `foregroundServiceType` stay in the `:app` manifest.
- Provider modules depend only on `:core`. Limit `:hearth-ui` dependencies to `:core` and `:engine-api`.
- `:core` exposes most networking + Room deps as `api(...)` so dependent modules don't redeclare them; `:engine` declares heavier backend deps (Media3, Readium, WorkManager, native MOBI CMake, etc.). `:app` owns Compose/navigation dependencies for login, settings bridges, and reader integration; `:hearth-ui` owns dependencies for the Hearth shell.

### Known architecture exceptions

- **Grimmory lives in `:engine`.** It is implemented as `com.enve.app.data.repository` classes rather than a standalone provider module. Keep changes behind the existing facades and do not increase its coupling to `:app`.
- **Some auth bindings are engine-owned.** OPDS, WebDAV, SMB, Grimmory, Jellyfin, Emby, and Kavita auth implementations are registered from the backend layer. Keep provider-specific behavior out of shared interceptors and authenticators.

---

## Common changes

### Add a library backend

1. Create a new Gradle module `:<name>` at the repo root. Copy `:plex/build.gradle.kts` as the template — Android library plugin, Kotlin + serialization + KSP + Hilt, `implementation(project(":core"))` only.
2. Add `include(":<name>")` to `settings.gradle.kts` and `implementation(project(":<name>"))` to `app/build.gradle.kts`.
3. Add the `BookSource` enum case in `:core/data/model/Enums.kt`.
4. Inside the new module:
   - `api/<Name>Api.kt` — Retrofit interface. Use `http://localhost/` placeholder path; `DynamicUrlInterceptor` rewrites it to the connection's serverUrl at request time.
   - `dto/<Name>Dto.kt` — wire DTOs. Anything cross-provider goes in `:core/data/remote/dto/`; provider-specific shapes stay here.
   - `<Name>Repository.kt` — domain logic. Use the `scoped()` pattern from `PlexRepository.scoped()` to read the right `(serverUrl, token)` for the current `ConnectionScope`.
   - `<Name>ProviderAdapter.kt` — thin delegate implementing `ProviderAdapter`. Override the methods the backend actually supports; others fall back to the interface defaults.
   - `di/<Name>Module.kt` — Hilt wiring. One `@Binds @IntoSet` for the adapter, one `@Provides` for the Retrofit API.

```kotlin
@Module
@InstallIn(SingletonComponent::class)
abstract class <Name>Module {
    @Binds @IntoSet
    abstract fun bind<Name>Adapter(impl: <Name>ProviderAdapter): ProviderAdapter

    companion object {
        @Provides @Singleton
        fun provide<Name>Api(retrofit: Retrofit): <Name>Api =
            retrofit.create(<Name>Api::class.java)
    }
}
```

If the backend has its own progress endpoint, override `syncAudiobookProgress` / `syncEbookProgress` / `fetchAudiobookProgress` / `fetchEbookProgress` on the adapter. If it has a special protocol (KOReader-style), write a sink class — `BookloreKoreaderSink` is the existing example.

If the backend needs provider-specific request signing, implement `AuthHeaderStrategy` in the provider module and bind it with `@Binds @IntoMap @AuthHeaderStrategyKey(BookSource.<NAME>)`. If it supports token renewal or password fallback, implement `TokenRefreshStrategy` and bind it with `@TokenRefreshStrategyKey`. Do not add provider-specific branches to `AuthInterceptor` or `TokenRefreshAuthenticator`.

### Add a per-provider batch sync (recently-played path)

1. Implement `ProviderSyncStrategy` inside the provider module (`<name>/sync/<Name>SyncStrategy.kt`). Mark `@Singleton`, use `@Inject constructor`.
2. Set `id`, `displayName`, and implement `sync(force, launchOptimized) -> ProviderSyncResult`.
3. Own your own throttle clock (`@Volatile private var lastSyncAtMs: Long? = null`, 60s minimum unless `force`).
4. Add one `@Binds @IntoSet` line to the same `<Name>Module.kt` that registers your `ProviderAdapter`:

```kotlin
@Binds @IntoSet
abstract fun bind<Name>SyncStrategy(impl: <Name>SyncStrategy): ProviderSyncStrategy
```

`RecentlyPlayedSyncService` enumerates and dispatches automatically. Don't add anything to `SyncCoordinator` for this — strategies and per-book sync are intentionally separate.

### Persist state

Use a dedicated store for new state. Keep it out of `AggregatorRepository`, `SyncCoordinator`, and `PreferencesManager`.

1. New file under `data/local/` (or a sub-folder if it has companions): `<Thing>Store.kt`.
2. `@Singleton class <Thing>Store @Inject constructor(...) { ... }`.
3. Persistence keys live as `private const val` at the top of the file.
4. Expose a typed API. Don't expose generic `save<T>` / `load<T>` helpers across the public surface.
5. Hilt injects it where needed. No DI plumbing in callers.

If the data is multi-row tabular, use a Room `@Dao` instead — see `BookCacheDao` for the canonical pattern (suspend writes, suspend reads, Flow observers).

### Add observable sync status to a UI surface

Add a `MutableStateFlow` (or `MutableSharedFlow` for events) to the relevant service as `private` with a public `Flow` view:

```kotlin
private val _state = MutableStateFlow(...)
val state: StateFlow<...> = _state.asStateFlow()
```

ViewModels collect the flow and re-expose to UI as `StateFlow<...>` via `stateIn(viewModelScope, ...)`.

### Touch credentials (any backend)

- `CredentialVault` (EncryptedSharedPreferences) only. Never DataStore for tokens.
- No token logging — not even truncated. Release builds already pass `HttpLoggingInterceptor.Level.BASIC` so headers don't leak; never raise that to `HEADERS` for release.
- Prefer headers (`Authorization: Bearer …`, `X-Plex-Token`, etc.) over URL query params.
- Verify against the backend's API docs before changing the auth flow.
- For per-connection credentials, use `CredentialVault.<key>KeyForConnection(connectionId)` so two accounts on the same host don't collide.

---

## Working with Git

- Run Git commands from the repository root and inspect the current status before editing.
- Preserve unrelated changes in a dirty worktree.
- Keep commits focused and use short, descriptive messages.
- Follow the branch and pull-request workflow chosen by the repository or fork owner.
- Do not push, merge, rewrite history, or open a pull request unless the person directing the work asks for it.
- Never commit `local.properties`, `.agent-lock`, signing material, credentials, private server data, downloaded media, diagnostics, or build products.
