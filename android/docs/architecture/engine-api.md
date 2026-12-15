# Engine API Contract

`:engine-api` is the only surface the Compose UI is allowed to call. It holds pure interfaces and UI-state DTOs, depends on `:core` alone, and contains no implementations and no Hilt modules. Backend implementations live in `:engine` and are bound to these interfaces in `com.enve.app.hearth.FacadeModule`, which Hilt aggregates at the `:app` build.

The dependency graph enforces this: `:hearth-ui` cannot see an engine class, so a UI ViewModel cannot inject one. See [module-boundaries.md](module-boundaries.md).

## Rules

- **Start playback through `PlaybackFacade.open(book)`.** Never construct a media session or touch `AudioPlaybackManager` / `PlaybackService` from the UI.
- **Library reads and mutations go through `LibraryFacade`**, never a provider repository or `AggregatorRepository`.
- **The UI never touches `ConnectionScope`.** Facade implementations run scoped reads through the connection-aware resolvers and hand the UI aggregated results.
- **Value types come from `:core`** (`Book`, `Chapter`, `Library`, `BookSource`, `AppMediaType`, `ProviderConnection`). UI-state DTOs with no `:core` equivalent live beside their facade in `:engine-api`. No parallel model hierarchies.
- **State is exposed as `Flow` / `StateFlow`.** ViewModels combine facade flows and re-expose a single `StateFlow<UiState>` via `combine(...).stateIn(viewModelScope, WhileSubscribed(5000), initial)`.

## Facades

| Facade | Backed by | Surface |
|---|---|---|
| `ListeningPositionFacade` | Profile-bound listening-position matcher and applier | Snapshot sharing, ranked library candidates, manual search and explicitly confirmed local/provider progress updates. |
| `LibraryFacade` | `AggregatorRepository`, `BookCacheDao`, paging sources | Home and library flows (`continueBooks`, `recentlyAdded`, `downloaded`, `allBooks`, `libraries`), series/author/shelf browsing and paging, edition links, collection membership, progress and finished mutations. |
| `PlaybackFacade` | `AudioPlaybackManager` via `MediaController` | `transport` / `nowPlaying` / `queue` StateFlows, `open`, `playAll`, queue mutation, transport controls, an error `SharedFlow`. |
| `PlayerSessionFacade` | `PlayerChapterService`, `PlayerBookmarkService`, `PlayerSleepTimerService`, `PlayerProgressService`, `PlaybackChapterStore`, `PlayerReadAloudService` | Chapter list and current index, bookmark CRUD and seek, sleep timer including end-of-chapter, synchronized read-aloud sentences and sentence seeking. |
| `AnnotationsFacade` | `AnnotationRepository`, `ReaderAnnotationDao` | Per-book annotation flow, tags, refresh, update, delete. |
| `SourcesFacade` | `ConnectionRegistry`, `CatalogImportStore` | Connection list, enable/disable, edit, remove, and `catalogIssues`: recorded import reports per enabled connection. Provider auth flows stay in their own Activities. |
| `DownloadActivityFacade` | `OfflineDownloadManager`, `ComicOfflineService` | `activeTransfers` for the shell download indicator and `retryableFailureCount`: failed audiobook downloads whose saved request can still be retried from Downloads. |
| `ClubsFacade` | `ClubsStore` | Book Clubs account, clubs, reads, discussions, and `copyLinks`: the club and read each locally linked copy belongs to, keyed by the exact book key. |
| `PreferencesFacade` | `PreferencesManager` (DataStore) | Typed slices only — theme mode, OLED, accent, text scale, reduce motion, skip intervals, default speed, library layout/sort/filters, start tab, home section order. Not a whole-store passthrough. |
| `EinkFacade` | `EinkManager`, `EpdRefreshManager` | `state: StateFlow<EinkState>`, `requestFullRefresh(view)`, `requestPageTurnRefresh(view)`, mode / refresh-strength / bold-text writes. See [eink.md](eink.md). |
| `ServerToolsFacade` | Per-provider admin and stats APIs | Available targets plus stats, achievements, highlights, bookmarks, history, and related books per connection. |
| `BookOrbitFacade` | BookOrbit provider repositories, `BookOrbitSmartScopes`, `BookOrbitBookDrop` | Insights, achievements, the account-wide highlight hub, saved smart scopes with paged book queries, and the Book Drop inbox (list, import, edit, apply fetched details, approve, discard). Failures surface as `BookOrbitToolException` with a reason; a missing permission is never reported as an empty list. |
| `PendingBookMutationsFacade` | `PendingBookMutationStore`, `PendingBookMutationReplay`, `PendingBookMutationScheduler` | Durable personal-rating and reading-status edits. Each edit is saved locally before sending a mutation. Only the current edit for its source, connection, account, book and kind can be acknowledged. `pending` drives the waiting, retry and discard states. Replays on profile activation, reconnect and foreground. Marking a Grimmory ebook unread is local only because Grimmory has no conditional reset: the cache, staged ebook progress and older reader checkpoints for the selected file are cleared, Grimmory is never written, and a `LOCAL_ONLY` edit records the reason. It is never replayed; older queued Grimmory ebook `UNREAD` edits are parked the same way without a request. While it exists, server progress no newer than the reset is ignored and newer reading is accepted. Discarding it or choosing another status replaces it. Progress pushes use `PendingProgressPushDao`. |
| `StoryAlignFacade` | StoryAlign job pipeline | Job and candidate-pair flows, create / cancel / retry / delete. |
| `PodcastsFacade` | `AggregatorRepository` → `ProviderAdapter.getPodcastShow`; `PodcastFeedClient` for the show's RSS feed | Podcast show metadata and its stored episodes (episode `Book`s carrying `episodeId` / `podcastLibraryItemId`), plus feed-only RSS episodes merged in (`podcastEnclosureUrl` set; streamed from the enclosure with local-only progress). All play through `PlaybackFacade.open`. |
| `SleepDataFacade` | `HealthConnectSleepDataFacade` | Sleep-session snapshot for the sleep-tracking surfaces. |

Readium, downloads, and per-book sync are not yet behind facades. Reader Activities in `:app` still talk to `ReadiumManager`, `OfflineDownloadManager`, and `SyncCoordinator` directly, because those engines need Android lifecycle integration. New general-purpose UI must not follow that path — add a facade instead.

## Read-aloud inside the player

The player’s Read control replaces the cover with the current chapter’s synchronized text while retaining the audiobook transport, speed, sleep timer, chapters and bookmarks. `PlayerSessionFacade.readAloud` carries the active book key, sentence list and active sentence. Sentence seeks use whole-book milliseconds and reject stale book state.

`PlayerReadAloudService` reads EPUB media overlays in the captured profile graph. Narrated EPUBs extract their embedded audio into that profile’s cache and use ordinary audiobook playback. Their measured audio timeline takes precedence over external audiobook tracks. Linked audiobooks use matched track names and durations, or a duration-checked overlay timeline. EPUB cache identity includes the connection; reused offline files require a matching manifest identity.

The Compose panel has no reader-engine dependency. It follows the active sentence, supports tapping to seek, and respects reduced motion and e-ink settings.

Verified October 6, 2026: debug, test APK and minified release builds passed with no new compiler warnings. Core, engine, Hearth UI and app unit suites reported 894 tests with one skipped and zero failures; ten cover player narration timing. Pixel 7a instrumentation reported OK (149 tests, five skipped), including both player text-panel tests. A two-chapter local narrated EPUB passed Listen, sentence seeking across files, chapter navigation, highlighting after background playback, and reopening through the mini-player. The same fixture was exercised in the iOS player on iPhone Air Simulator; AllTests passed 1,247 tests with ten skipped and zero failures. Existing iOS audio-session runtime warnings remain; Xcode's diagnostic collection timed out after the tests, with a successful exit and a Passed result bundle. Real-server alignment and physical iPhone checks remain separate acceptance checks.

## Binding pattern

```kotlin
// :engine
@Singleton
class LibraryFacadeImpl @Inject constructor(
    private val repo: AggregatorRepository,
    private val cache: BookCacheDao,
) : LibraryFacade { /* delegate */ }

// :engine — com/enve/app/hearth/FacadeModule.kt
@Module
@InstallIn(SingletonComponent::class)
abstract class FacadeModule {
    @Binds @Singleton
    abstract fun bindLibraryFacade(impl: LibraryFacadeImpl): LibraryFacade
}

// :hearth-ui
@HiltViewModel
class HearthHomeViewModel @Inject constructor(
    private val library: LibraryFacade,
    private val prefs: PreferencesFacade,
) : ViewModel()
```

## Adding a facade

1. Define the interface and any UI-state DTOs in `engine-api/src/main/java/com/enve/engine/<area>/`.
2. Implement it in `engine/src/main/java/com/enve/app/hearth/<Name>FacadeImpl.kt` as a `@Singleton` with `@Inject constructor`.
3. Add one `@Binds @Singleton` line to `FacadeModule`.
4. Inject the interface into the `:hearth-ui` ViewModel that needs it.

Keep the facade thin. It exists to hide backend types from the UI, not to become a second place where domain logic lives.

### Series downloads

`LibraryFacade.downloadStates(books)` reports queue state for a whole list in one flow, and `supportsDownload(book)` says whether the per-book downloader can take a work. The Library's Download series action uses both with the existing `download(book)` call: it queues works in reading order, skips downloaded, queued and unsupported ones, and retries failed ones. Progress comes from the download stores, so it survives navigation. A Silo series is collected through `remoteCatalogPage` with an exact series request in the displayed source, library and media scope. Every library cursor is followed, bounded by repeated-cursor detection, a restart limit and a page cap; an incomplete traversal is reported to the user instead of being treated as the whole series.

### Kavita shelves

`kavitaShelfConnections`, `kavitaWantToRead`, `kavitaReadingLists` and `kavitaReadingListEntries` are read-only. They use `POST /api/want-to-read/v2`, `POST /api/ReadingList/lists` and `GET /api/ReadingList/items` inside the connection's scope, page by page, and fetch a list's items only when it is opened. Entries keep the server's order and resolve to the cached issue for that exact chapter, including the legacy series-ID alias. Excluded libraries are left out. A server that answers 404 or 405 hides the shelf; other failures surface with Retry.

### Import notices

`LibraryFacade.importIssues` exposes undismissed catalog notices for the active profile. `dismissImportIssues` hides the supplied reports without marking their imports complete or deleting books. Dismissal is persisted separately from diagnostic status; recording a new import attempt resurfaces failures. The library presents a compact count, bounded expandable source/library details, Retry, and Dismiss. HTTP 401/403/404 statuses are retained when available without retaining raw server response text.

Changing an existing connection URL schedules a refresh using the current registry entry. Old endpoint diagnostics and provider caches are invalidated after acquiring the refresh lock, so an older in-flight import cannot restore stale errors afterward. Books stay available until a complete refreshed catalog can reconcile them. A connection-address edit no longer immediately deletes its cached books.

### Source and sync status

Hearth and Settings report only what was observed. `SourcesFacade.catalogIssues` carries every recorded import report, including dismissed ones, so a source row and its detail page name the failure and offer Retry, or Sign in again for a 401 or a connection flagged for re-authentication. A source with no report and no live answer is shown as unknown; the enabled flag is never shown as proof of a working connection. Hearth uses the undismissed `LibraryFacade.importIssues`, matched to connections by connection key, and falls back to `refreshError`.

`LibraryFacade.syncOutcome` is the result of the most recent progress sync in this process: whether it ran, items pulled and pushed, and the sources that failed. It is `null` until a sync runs. `refresh()` records the last-sync time only when the catalog refresh reported no error and no sync source failed.
