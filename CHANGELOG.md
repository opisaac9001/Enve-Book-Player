# Changelog

## Unreleased

### iOS and Android

- Browse a complete series from an author’s page, including books you haven’t opened. Play All queues available audiobooks in reading order.
- Preview a book with Peek, look up a character in Story Guide, or return to a recent listening position.
- Sync reading activity and back up settings with WebDAV. Use Calibre reading positions and save Jellyfin audiobook progress through the user data endpoint.
- On Android, cast to Sonos and DLNA speakers from the same menu as Google Cast.
- On iOS, BookOrbit sign-in now keeps the app’s redirect and sign-in parameters when the server includes its own. iOS and Apple TV use the same EPUB extraction limits.

### Android 1.2 build 65 and iOS 1.2.9

- Create a cover collage from Journal recaps. Choose the dates, books, layout and statistics, then share one or more PNGs.
- Open a cited Librarian passage over the current EPUB page. Jump to the passage or return to the conversation without losing your place.
- Upload a downloaded EPUB to a selected Grimmory library from book details. Enve links the indexed copy and carries reading progress across.
- Browse Kavita reading shelves and download a series. On iOS, check library and sync status in Settings.
- On Android, imported reader fonts appear in the font picker and Bionic Reading survives reopening a book. On iOS, the player adapts to a closed Duo in landscape, and Readium reapplies the spread layout as chapters load.
- iOS requests smaller Emby catalog pages and keeps distinct server items that share a title or author. Thanks to Joshua Appleman (#70 and #71).
- Book Clubs adds multiple server connections on iOS, a browser reader, community discussions and self-hosted account management.

### BookOrbit / Android 1.2 build 64

- Keep Read and Listen together for titles with an audiobook and an EPUB. Read opens the narrated EPUB when one is available.
- Resume Read Aloud at the saved point in a sentence and preserve exact text bookmarks across devices.
- Send credentials on the first BookOrbit request after Android sign-in.

### Android 1.2 build 63 / iOS Silo catalog fixes

- Browse the complete Silo catalog with server-side filters and searchable author, series, and narrator directories.
- Fix ebook series and reading-status results on older Silo servers, including build 2249.
- Preserve selected libraries and media types across filtering and pagination.
- Verify catalog compatibility against Silo builds 2249 and 3023.

- iOS loads Silo libraries a page at a time and checks recent additions on refresh.
- BookOrbit adds queued offline edits, smart library filters and Book Drop on both platforms.
- Android build 58 reduces memory use during large library refreshes and fixes OPDS opening, narration interruptions and E-ink navigation.
- iOS recovers expired Plex connections and checks server progress before resuming playback.

## iOS 1.2.7 / Android 1.2 build 57 — 2026-11-13

- Updated Silo to the new native API, including profiles, downloads, progress and annotations.
- Fixed books opening at the beginning with BookBridge/KOReader, filters resetting while libraries load, and recommendations on newer Grimmory servers.
- Added more offline narrators, voice previews and model download controls.
- Improved PDF controls, comics, imports, podcasts and download recovery.
- Cleaned up the reader and player layouts, plus a bunch of smaller fixes.

Thanks to [DiegoBM](https://github.com/DiegoBM) for the Android PDF page-adjust controls and saved per-book setting in [#36](https://github.com/opisaac9001/Enve-Book-Player/pull/36).

## Android 1.2 build 56 / iOS 1.2.7 — 2026-10-29

Release source for iOS 1.2.7 (build 2) and Android 1.2 build 56.

- Share book positions by QR code across iOS and Android for audiobooks, podcasts, ebooks, PDFs, and comics. Reading codes bundle all available CFI, Readium text and DOM anchors, chapter offsets, percentage, and page information; receiving devices confirm the matching copy before applying the position.
- Preserve deliberate rewinds, beginning-of-book positions, and profile isolation when saved server progress or reader checkpoints are older than an accepted code.
- Save Android EPUB navigation after an old location fails to restore. Sync Center now reports Grimmory failures and records successful manual syncs.
- Preserve the confirmed reading position across navigation, reflow, closing, and offline reopening.
- Fit overflowing tables and preformatted text while preserving publisher styling for content that already fits.
- Open illustrations in a zoomable viewer with captions and return to the same passage.
- Resize EPUB text with a pinch gesture and improve reading-time estimates by excluding jumps and idle time.
- Restore Android selection handles for hyphenated first words.
- Improve Hardcover matching, reading status, and progress updates on both platforms.
- Refine reader controls, PDF navigation, library filters, profiles, and local read-aloud generation. iOS also updates cloud-source setup, catalog recovery, and tvOS reading and playback.
- Remove unused code and redundant comments, sanitize internal review notes, and update dependency acknowledgements and release checks.

### Verification

- iOS: 1,787 tests passed, 36 skipped with parallel execution disabled for shared playback fixtures; all-format sharing, audio QR/scanner, and cached-library UI checks passed on iPhone Air. tvOS build and reader/playback checks passed; StoryAlign passed 32 package tests.
- Android: 1,545 unit tests passed, one skipped; 63 connected tests passed, followed by seven focused reader and sync-status checks for the EPUB restore fix, 19 sharing checks for richer reading positions, and a local-book CFI restoration check. Debug and minified release builds and the acknowledgement inventory passed.
- Reader quality: four iOS interaction checks passed across Readium and Foliate, plus 13 Android rendering, selection, offline-opening, and checkpoint checks.
- Sensitive-source and provenance checks passed on both platforms.

Existing SMB dependency and CloudKit conformance warnings remain. Physical-camera exchange and live-provider account workflows are outside this verification. The signed Android APK and matching source are attached to [build 56](https://github.com/opisaac9001/Enve-Book-Player/releases/tag/v1.2.56). iOS App Store distribution is separate.

## 2026-10-19

Source update for iOS 1.2.6 and Android 1.2 build 55.

- iOS adds comic series, volumes, and specials; streamed Kavita and Komga pages; consistent offline availability; and bounded reading cache.
- iOS includes reader, playback, authentication, profile, and download fixes, plus an Audiobooks only preference.
- Prevent a crash when queued library updates finish after switching profiles.
- Android keeps skip-button numbers proportional to their icons at larger text sizes.
- Series queries and presentation state have separate files. Unused helpers, duplicate logic, and temporary implementation notes were removed.

### Verification

- iOS: 1,518 tests passed, 32 skipped. Comic navigation and accessibility checks passed on iPhone Air and iPad; tvOS and Watch builds passed.
- Android: 1,287 unit tests passed, one skipped; debug and minified release builds passed. Pixel playback and skip controls were exercised at enlarged text size.
- Sensitive-source and provenance checks passed on both platforms.

Existing SMB dependency compiler warnings remain. Live-provider tests requiring local configuration and physical-device comic performance checks remain outside this verification.

## 2026-10-09

Public source update to iOS 1.2.6 and Android 1.2 build 53.

Both platforms include separate user profiles, provider and sync fixes, reader improvements, and code cleanup.

- [iOS changes](ios/CHANGELOG.md)
- [Android changes](android/CHANGELOG.md)
- [Signed Android APK and corresponding source](https://github.com/opisaac9001/Enve-Book-Player/releases/tag/v1.2.53)

### Verification

- iOS: 1,267 tests passed, ten live-service tests skipped; simulator build and launch passed.
- Android: 2,244 tests passed, two skipped; debug build, release lint, and acknowledgement inventory passed.
- Sensitive-source and asset provenance checks passed for both platforms.

Existing bundled iOS library compiler warnings and Android lint warnings remain. Live-provider and hardware checks listed in the platform testing guides remain open.

## 2026-09-28

This brings the public source to iOS 1.2.5 and Android 1.2 build 52.

Most of this update is reader and sync work: keeping the right position between devices, getting listen-along resume right, and fixing highlights and provider quirks. Both apps also get expanded OPDS support and a rest-your-eyes reminder.

- [iOS changes](ios/CHANGELOG.md)
- [Android changes](android/CHANGELOG.md)

The previous public snapshot contained iOS 1.2.3 and Android build 51. These notes cover source changes; they do not announce a new App Store or APK release.

### Verification

- iOS: 1,149 tests passed, eight live-service tests skipped; simulator launch checked.
- Android: debug and release builds passed, with 191 app unit tests passing.
- tvOS and Wear OS builds passed.
- Secret scans and bundled-asset provenance checks passed for both platforms.

iOS testing reported SMB dependency compiler warnings and audio-session runtime warnings.

### Verification limits

The signed Android build 52 APK has not completed its Pixel install-and-launch check because the USB connection dropped during transfer. This source update does not publish that APK. Live-provider and hardware checks still listed in the platform testing guides remain open.
