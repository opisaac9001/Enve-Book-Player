# Changelog

Release notes for the Android app. Versions are `<name> build <code>`, matching `versionName` and `versionCode` in `app/build.gradle.kts`.

## Unreleased

- Open an ebook to see its author, description and series, even when the book hasn’t been opened before. Browse the full series from an author’s shelf and queue its available audiobooks in order.
- Preview a book with Peek, look up characters in Story Guide, and return to a previous listening position from the player.
- Sync reading activity and back up settings over WebDAV. Use Calibre reading positions with compatible OPDS libraries.
- Save audiobook progress through Jellyfin’s user data endpoint. Emby keeps its existing sync method.
- Choose a Sonos room or a DLNA speaker from the Cast menu alongside Google Cast devices.

## 1.2 build 70

- StoryAlign now reads audiobooks from Local Files in playback order. If a job failed with an offline download error, tap Retry to use the original pair.
- Read-aloud EPUBs now identify M4B narration as MP4 audio.

## 1.2 build 65

- Share cover collages from Journal and preview Librarian citations inside the reader.
- Choose a Grimmory upload destination from book details and sync progress after the EPUB is indexed.
- Browse Kavita reading shelves and Silo catalogs, and queue downloads for a whole series.
- Select imported fonts in either EPUB engine and keep the Bionic Reading setting across book reopens.

## 1.2 build 58 (unreleased)

- Reduce memory use during library refreshes and preserve Audiobookshelf narrators and download status after sync.
- Fix E-ink navigation, encrypted preference recovery and interrupted narration.
- Import EPUB and AZW3 from Files. Some file managers offer Enve for other formats with the same generic file type. Enve rejects unsupported files when opened.
- Queue offline BookOrbit edits and add smart library filters and Book Drop.

## 1.2 build 57 — 2026-11-13

- Move native Silo connections to API v2, including profiles, downloads, progress and annotations.
- Fix BookBridge/KOReader resume and keep saved library filters while sources load.
- Support both stable and development Grimmory recommendations.

- Add optional offline Kokoro, Supertonic 3, Pocket TTS and Phonon narration with downloadable models and voice selection.
- Import books from cloud document providers and turn web stories into local EPUBs.
- Show download progress above navigation and open the download hub from the progress pill.
- Add source-scoped library filters, separate reading and listening shelves, and an audiobook-only preference.
- Browse comics by series, volumes and specials, with next-issue navigation.
- Add saved per-book PDF Crop, Fit, Fill Height and Fill Width controls, contributed by [DiegoBM](https://github.com/DiegoBM) in [#36](https://github.com/opisaac9001/Enve-Book-Player/pull/36).
- Add PDF pan and zoom.
- Improve linked read-along with passage preparation, retry controls, word timing and reading-to-listening handoff.

## 1.2 build 56 — 2026-10-29

- Preserve the confirmed reading position across navigation, reflow, closing, and offline reopening.
- Fit overflowing tables and preformatted text while preserving publisher styling for content that already fits.
- Open illustrations in a zoomable viewer with captions and return to the same passage.
- Resize EPUB text with a pinch gesture and improve reading-time estimates by excluding jumps and idle time.
- Restore both native selection handles when selecting a hyphenated first word.

- Share all available EPUB position anchors together: CFI, Readium locator, text and DOM anchors, chapter offset, and percentage.
- Save explicit EPUB navigation even when an old reading location cannot be restored, so closing and reopening the reader preserves the new position.
- Report Grimmory ebook sync failures in Sync Center, record successful manual sync times, and distinguish an unrun sync from an up-to-date library.
- Keep skip-button numbers proportional to their icons at larger text sizes.
- Hide download actions for local files in book details, library menus, and bulk selection.
- Load TorBox source lists concurrently, use its normal API cache, and skip WebDAV folders outside selected roots.
- Exclude expired TorBox files even when their downloads previously completed.
- Share TorBox catalog scans across screens, show API books before WebDAV finishes, and fetch fresh lists on manual refresh.
- Probe the current and next cloud audio tracks before the remaining tracks.
- Match TorBox WebDAV filenames with omitted ampersands without duplicating their API tracks.

## 1.2 build 52 — 2026-09-28

Changes since the Android build 51 public snapshot.

### Reading and sync

- Added passages to reading-position conflicts so you can see where each device left off.
- Fixed stale positions overwriting newer server progress when opening a book. Enve also recognises deliberate rewinds and ignores its own sync updates.
- Improved Audiobookshelf listen-along resume, EPUB positions, and chapter matching. An empty reading or listening position no longer replaces a saved one.
- Imported highlights are checked against the book text. Highlights that cannot be located stay saved and are retried.
- KOReader links now detect replaced EPUB files and update their hashes.
- Expanded OPDS browsing, downloads, sign-in, and reading-progress support.
- Fixed provider metadata and progress handling for Komga, Kavita, Grimmory, Jellyfin, Emby, and TorBox.
- Listening on downloaded or offline Audiobookshelf books now counts in Audiobookshelf's listening stats, and listening time is no longer lost when a sync fails.
- Jellyfin, Emby, Plex, and Silo show Enve in Now Playing and record listening in their play history. Jellyfin no longer resets positions early in an audiobook, and other apps resume multi-file books on the right file.
- Kavita reading statistics load again, and finishing a book reaches its last page so Kavita counts it.
- Grimmory receives one session per stretch of listening with active reading time and the correct file type. BookOrbit sessions also use active time.
- Plex progress is saved per track on both platforms, so iOS and Android share positions.

### Android

- Added cards to Continue Reading and Continue Listening with progress, chapter, and time or page, plus a matching top card with Read and Listen buttons for paired books.
- Jellyfin and Emby progress now syncs; it was being skipped.
- Opening a book's details or downloading no longer interrupts your Audiobookshelf listening session, and each install has its own device ID for Audiobookshelf and Komga.
- Grimmory sessions that fail to upload are retried, and the stats screen uses your recorded listening time.
- The Stats Hub says when Audiobookshelf can't be reached and offers a retry.
- Added standalone Wear OS listening for Audiobookshelf and Grimmory, with phone-based linking, offline downloads, playback, and progress sync.
- StoryAlign keeps the previous read-aloud book when a new alignment scores worse. You can restore the earlier version yourself.
- Fixed BookOrbit highlights with attached notes not appearing in the reader.
- Fixed reader page restoration, PDF page counts, comic edge taps, and highlight handles across paragraphs.
- Removed unavailable libraries during refresh and stopped requesting covers for missing books.
- Fixed repeated progress updates after an audiobook finishes and preserved reading positions when toggling reader controls.
- Improved podcast episode lists, search labels, and large-library queries.
- Added a configurable rest-your-eyes reminder.

## 1.2 build 46 — 2026-08-29

### Added

- Wear OS companion app with transport control, recent books, and sleep-timer control
- Sleep tracking backed by Health Connect
- Server tools hub — per-connection stats, achievements, highlights, bookmarks, and history
- BookOrbit and Silo providers, and BookOrbit reading insights
- Playback automation contract for broadcast-intent control
- Android Auto browsing, playback controls, voice search, and artwork
- EPUB page labels in the reader, offline-first opening of downloaded ebooks, and expanded text-selection tools

### Distribution and privacy

- Added in-app open-source acknowledgements and an exact release dependency inventory.
- Pinned Enve-managed Qwen and Whisper model downloads to verified revisions and SHA-256 digests.
- Added model download disclosures and expanded Health Connect, Google service, and model-download privacy disclosures.
- Recorded exact libmobi, whisper.cpp, and jcifs-ng provenance and LGPL replacement instructions.

### Pending release-candidate verification

- Android Auto on a compatible car or Desktop Head Unit.
- Wear controls and sleep-timer behavior on physical Wear OS hardware.
- Remote and downloaded playback on physical Cast hardware.
- Komga reading-direction behavior with an affected library.

## 1.2 build 29 — 2026-07-22

### Added

- Chromecast support for remote audiobooks and locally downloaded audio.
- Persistent playback queue with Play All actions.
- Volume leveling with configurable strength.
- Automatic offline downloads for upcoming books in started series.
- Android Assistant actions to resume playback or play a downloaded audiobook.
- Multi-select actions for adding books to collections.
- Media-notification controls for configurable rewind, fast-forward, play or pause, and next chapter.

### Fixed and improved

- Restored Audiobookshelf in-progress catalog loading and improved refresh fallback behavior.
- Corrected Audiobookshelf ebook classification.
- Applied Komga RTL/LTR reading-direction metadata and persisted per-book overrides.
- Made the Now Playing notification open Enve when its non-control area is tapped.
- Updated the EPUB reader to the current Readium implementation and fixed a Compose crash when opening books.
- Improved BookOrbit progress sync.
- Fixed Emby authentication routing and cover artwork.
- Filtered non-book libraries from supported media-server sources.
- Improved empty-library onboarding and Android 16 compatibility.

### Pending verification

- Komga RTL/LTR metadata and per-book overrides still need confirmation with an affected Komga library.
- Notification tap behavior and configurable playback controls still need confirmation on a release build.
- Chromecast playback for both remote and downloaded local media still needs end-to-end testing on physical Chromecast hardware.
