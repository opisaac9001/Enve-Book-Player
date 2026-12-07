# Silo catalog browsing

The library's Books view queries Silo directly for ordinary browsing, text search, genres, languages, selected authors/narrators/series, and reading status. It loads 50 summary cards per library and follows opaque cursors with Load more. Changing the query, filters, media type, source, library or connection cancels the previous request and starts a new traversal. Text entry is debounced by 250 ms.

Unfiltered browsing uses `GET /api/v2/catalog`; filtered requests use `POST /api/v2/catalog/query`. Values within one category are ORed, and categories are ANDed. Filtering happens before pagination. The POST endpoint accepts at most 100 items; Enve requests 50. Summary cards do not trigger per-book detail calls. Opening a book or starting a download resolves its details on demand, retaining summary language and genres if the detail response omits them.

Genre and language options use `/api/v2/catalog/filters/search`, after checking `facet_value_search` in `/api/v2/catalog/search/capabilities`. The sheet displays up to 24 matching options per category plus selected values. A hint explains when more matches exist. Servers without this capability show an update/retry message rather than treating a capped facet list as exhaustive.

Title ascending and recently added descending are supported. Other sort selections use title order with a visible explanation. Personal/Goodreads ratings and unrestricted series membership/standalone filters operate on cached books and are labeled accordingly. A selected series name can be queried remotely. Downloaded remains a local filter. The cache-backed library view includes at most 1,200 ordinary Silo rows plus downloaded/in-progress rows; these local-only results may be incomplete. Non-Silo sources retain their existing behavior. Saved-list membership resolves individual book keys instead of loading the complete Silo mirror.

Refresh imports only 12 recent summary cards per Silo library and never uses that partial response to delete cached books. A successful Silo refresh clears its prior import warning without authorizing cache deletion. Existing detailed records are preserved. Viewed pages insert missing summary records in a single batch so playback queues and progress have stable identities; existing rows are not replaced. Paging does not authorize catalog deletion. Reader launch resolves an unknown format before choosing the EPUB, PDF or comic reader.

Failed refreshes keep previously loaded results for the same query. Successful libraries replace only their own results; paging failures retain their continuation for retry while other libraries advance. Initial connectivity failures fall back to matching downloaded files, validated through the download stores rather than the cached download flag. There is no 40-book limit on this fallback. Library/account exclusions and media/genre/language/text filters remain in effect. Authentication, TLS, decoding and server failures remain visible errors; they are not silently reported as an empty or offline library. Interactive requests have a 15-second timeout and retain per-connection request scope.

Implementation boundaries:

- `core/data/provider/RemoteCatalogBrowsing.kt`: shared provider contract and request types.
- `silo/SiloRemoteCatalog.kt`, repository and adapter: wire protocol and summary/detail mapping.
- `engine-api/library/RemoteLibraryCatalog.kt`: UI-facing requests and results.
- `engine/hearth/RemoteLibraryCatalog.kt`: enabled connection/library scope, paging, metadata overlay and verified-file fallback.
- `hearth-ui/library/LibraryRemoteCatalog.kt`: request policy, cancellation, pagination and filter option state.

Author, narrator and series tabs list server names and use the library search field for prefix matches. Audiobook libraries page `GET /api/v2/catalog/audiobook-groups` (`group_by`, `sort=name`, `skip_total=true`, 200 names per request) on demand with Load more. Each library keeps its own cursor; a failed page keeps the names already shown and its incoming cursor for retry, and a search, media, scope, connection or refresh change discards paging. Ebook libraries show the whole `/catalog/filters` vocabulary, which the server caps at 1,000 names, and search through `/catalog/filters/search` with a limit of 50. A capped vocabulary, a capped search, or a continuation the server can no longer honor shows a hint to narrow the search instead of presenting the list as complete. The provider reads the library type from `/user/libraries` before the first request so an ebook library never receives an audiobook-group query; continuations skip that lookup. Choosing a name opens paged books and adds a removable, persisted filter. All Sources merges the complete locally indexed non-Silo name list with those server values. Source-specific non-Silo grouping remains unchanged.

The provider, engine and UI unit suites cover wire requests, filter matching, error classification, cursor handling and stale-response cancellation. `SiloRemoteCatalogUiTest` is an opt-in connected-device lab check, using a loopback relay and a temporary family profile; its cleanup phase restores the previous profile. Ordinary test runs skip it.

## Parity verification, November 28

The reference is official Silo Apple revision `4d661fe17de0d12add29b428ffc7d51704e68a7f`. Catalog names use `/catalog/filters` with `skip_technical=true` for a 24-name preview per library and `/catalog/filters/search` for names beyond it. Genre rules use `contains`; language and contributor rules use `is`. Status rules encode JSON booleans. Android's Unread choice means unfinished, including in-progress titles; Downloaded remains local.

The provider recognizes `invalid_cursor`, repeated current cursors, and incomplete continuations. It makes one fresh first-page request with the original query and marks that result as a replacement. The engine reports replacement and failure library IDs separately. Paging failures retain their incoming cursor and report a retryable error, while successful libraries can advance independently. Catalog and name lookups use a 15-second deadline.

The regression fixture is `scripts/silo-catalog-fixture.py`. Run it on port 18764 and reverse that port to the Pixel 7a. Its data is invented: 120 books per library, one audiobook library and one ebook library in mixed mode, authors beyond the recent preview, and fault modes for failed paging, one failing library, failed refresh, and expired cursors. `SiloCatalogParityUiTest` is opt-in using `siloParity=run` for catalog parity or `siloParity=names` for the name directories. It creates a temporary profile and restores the prior profile in `finally`. If instrumentation is interrupted, rerun with `siloParity=cleanup` before starting another run. No customer server or library is used.

## Silo build-2249 compatibility

The live compatibility target is `ghcr.io/silo-server/silo-server:build-2249`, revision `cbb392e31039108b9ab5e61f467542c984a92cd8`, image digest `sha256:23048838ec7cab7f92b54d1a2c32b4a7d91e35c68bb60b12639792ec69bbdf34`. Testing uses a separate database with 120 synthetic audiobook catalog entries and 120 ebook entries.

This server requires an explicit `type=ebook` for ebook in-progress queries and ebook series queries/directories, even when `library_id` selects an ebook library. When the user has not selected a media type, the Silo provider resolves the library type through `/user/libraries` for these operations. The same valid request shape works without version detection. Narrator rules and directories use audiobook scope; incompatible ebook selections return no matches instead of sending rules the server rejects. Server name searches use the server's prefix-matching behavior.

`SiloCatalogBuild2249UiTest` is opt-in with `silo2249=run`. It reads a temporary `silo-2249-config.json` from private app files, containing only the lab username and access token, and connects through the reversed loopback port 57989. Its temporary profile and config are removed afterward; `silo2249=cleanup` restores an interrupted profile. It checks complete paging, status counts, names beyond the preview, ebook series, combined filters, empty results, cursor recovery, and the author-to-ebook UI flow. The lab catalog is seeded directly; this checks Enve's import/browse integration rather than Silo's filesystem scanner or media playback.

The Pixel 7a live run passed on November 28. Before the media-scope correction, the all-media in-progress check returned 30 instead of 60; afterward it returned all 60. Verified totals were 240 books, 60 in progress, 30 listening, 30 reading, 60 finished, 180 unread, and 120 for the author beyond the preview. Ebook-series preview/search, both media types' series filtering, audiobook narrator filtering, empty search, and invalid-cursor restart also passed.

## Library-scope compatibility follow-up

The media lookup accepts the same audiobook and ebook type names as library discovery (`audiobooks`, `audiobook`, `ebooks`, `ebook`, and `books`). It reads the type for the exact requested library ID. Catalog and directory requests retain that ID, existing library exclusions, and the active profile. Unknown, absent, manga, or video metadata produces an error before a series or untyped in-progress query; no unrestricted fallback is sent and no user configuration is added.

Regression tests cover these type names in mixed library lists, continuation requests, series previews/search, progress queries, and missing/unsupported metadata. The live-device check also verifies each individual 120-title library and an empty result when ebook media is requested from the audiobook library.

The final debug, instrumentation APK, and release builds passed with zero compiler/R8 warnings. Unit checks across `silo`, `engine`, `hearth-ui`, `core`, and `app` passed 1,987 tests with one existing skip.

The expanded Pixel 7a catalog/UI test passed against both build-2249 (26.740 s) and build-3023 (27.078 s), including the individual-library boundaries. Both runs restored the original profile and removed the temporary credentials.
