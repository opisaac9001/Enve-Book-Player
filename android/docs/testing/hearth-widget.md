# Unified Hearth widget

Verified locally on Pixel 7a (Android 17), 2026-09-14.

## Behavior

- **Your Hearth** keeps its receiver, and existing audio-widget placements still use it. Book Cover and Bookshelf, described below, are separate widgets.
- Shows the first book from `LibraryFacade.continueBooks`, in the same order as the app. Falls back to the first playable Up Next item. No fallback to arbitrary downloads, finished books, or the old snapshot.
- When both sections are empty: **Light a new fire**.
- Ebooks open their reader and show reading progress without audio controls. Linked/bundled ebooks resolve to the appropriate reading edition.
- Audiobooks have play/pause and, where space permits, skip controls. Starting a queued book preserves the rest of the queue.
- Read-along opens the narrated reader. An active narration also exposes play/pause, scoped to its exact book key and session ID; it cannot control another book's audio. After process death, Read along reopens the reader to resume narration there.
- Embedded M4B covers and single-book folder covers are supported. EPUB media-overlay references identify read-along books; merely containing an audio asset does not.
- Covers retain their aspect ratio. Compact, wide, and large layouts adapt controls to available space.

## Verification

```sh
./gradlew :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :engine:testDebugUnitTest :local:testDebugUnitTest :app:assembleDebugAndroidTest
adb -s DEVICE_SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
adb -s DEVICE_SERIAL install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s DEVICE_SERIAL shell am instrument -w -e class com.enve.app.widgets.WidgetRoutingTest com.enve.app.debug.test/androidx.test.runner.AndroidJUnitRunner
```

Debug and minified release builds passed with no errors or new warnings. The existing experimental-API warnings in the untouched `ReaderPreferencesTest` remain. Unit results: app 131, engine 186 (one skipped), local 3; zero failures/errors. These include 11 widget-selection/session-isolation tests. All seven widget instrumented tests passed, covering the single provider registration, reader routing, EPUB media-overlay classification, and live snapshot observation.

Device checks use Webster's dictionary EPUB, the full-cast Chamber of Secrets M4B, and the workspace's narrated Midnight EPUB, all with their own covers. Narration play/pause was verified against the actual media session, not just the icon. Reader routing for PDF/comics is instrumented-test coverage, not a full PDF/comic reading-session claim. Remote authenticated providers were not exercised in this pass.

Midnight has narration for the prologue and first chapter, not the entire novel. Its library percentage switches between narration-relative progress during playback and text-relative progress during reading; this existing reader/progress behavior is not changed here. The widget mirrors the library value and labels read-along progress "complete" rather than implying that the percentage always means text pages read. Audio play/pause, 30-second skips in both directions, resume after an app restart, and 2×2 / 4×2 / 4×4 resizing were exercised on the Pixel. Up Next fallback is covered by unit tests.

## Book Cover and Bookshelf widgets

On a Pixel 7a, a temporary Android widget host displayed the existing Your Hearth widget alongside two Book Covers and a Bookshelf. With the local test ebook, pinning a title, relaunching Enve, tapping the cover and opening the book from the shelf all worked. The reader routing tests also exercised returning to Hearth.

With a 160-second local M4B pinned, a tap started the stopped app process and resumed playback at eight seconds. Android’s media session reported the selected title and the expected changes for forward and backward skips, pause and resume. Opening the player showed the same paused position. The missing-art title stayed above the controls on the wide cover.

- **Book Cover** starts at 1×1 and can be resized. It follows active playback or the last opened book. Search by title, author, narrator or series to pin a single book. The progress bar, percentage, remaining time, playback controls and open-player button are optional. Skip buttons need enough width. The open-player button appears when the selected book is loaded.
- **Bookshelf** shows up to 12 books. Automatic mode includes the current book, recent books and the listening queue. Choose books to set a fixed order. The number of visible books depends on the widget size.
- Tap a cover to play or pause that audiobook, open the reader or toggle an active narration. When artwork is missing the widget shows the title. E-ink mode uses a black and white palette and square borders.
- Each placement has its own settings for each profile. On Android 12 and later, use the launcher's edit action to change the selection after placement. Removing a widget clears its settings.
- The widget publisher caches thumbnails inside the profile's storage and removes unused images. Reader taps look up the latest book in the active profile before opening it.

Suggested checks: place each widget at its minimum and maximum sizes. Test pinning, reconfiguring, and removing books, both after a force-stop and after a reboot. Check audio, ebook, paired, and read-along taps, each with the app process killed first. Switch profiles and lock a profile. Delete a widget and add it again. Test e-ink mode, TalkBack, and a book without artwork. Run the new instrumented tests in `WidgetRoutingTest` and the `WidgetLibraryTest` unit tests.

## Contributor provenance

This adapts Daryl's PR #21/#22 work to the requested single-widget design. The three original commits are retained in the public repository with Daryl's authorship:

- `338a6b466816ba37a9d14e8ef21e1e67ff7276d1` — ebook widget.
- `ef8d74425439d6ee4b9002569d3ecdcb58eb8809` — audiobook resize/artwork.
- `44b200141ae2856dfdf6593bfc9d66181084f800` — progress/control sizing.

The unified follow-up keeps the original contribution history intact. Its only ReaderViewModel edit supplies the read-along session's book key.
