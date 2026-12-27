# Web story import

iOS can save a web article or serial as a local EPUB. Open **Library → Add books → Import from link**, or **Add source → Web link**. Paste a complete HTTP or HTTPS address and choose **Preview** before importing.

Royal Road fiction pages expose a chapter list. The importer collects all pages of Royal Road's chapter table. Chapter links also look for the parent fiction page, preserving its published order. The preview offers **This chapter**, **From here**, or **Whole story** where applicable. The pasted chapter is selected when importing from a chapter link; a fiction index defaults to the whole story. Other websites import the current article and can expose a chapter list through `#chapters` or `.chapter-row` links containing `/chapter/<id>`.

For Archive of Our Own (AO3), paste a public work or chapter link. A chapter link selects **This chapter**. Choose **Whole story** to save the entire work and follow new chapters. Works that require sign-in or age confirmation are unavailable, even if you can read them in the browser.

For other sites that require sign-in or a verification step, use **Open in browser**. Navigate normally, then choose **Import this page** to preview the rendered page. Browsing uses an isolated, nonpersistent WebKit session. Enve does not bypass site access controls. A blocked, missing, or unreadable chapter stops the import rather than adding an incomplete book.

## Saved content

The EPUB preserves readable text, headings, emphasis, lists, code, and tables. It includes author and title metadata, ordered reader contents, the original source address, and a source link in each chapter. Scripts, forms, ads, navigation, comments, and CSS-hidden text are excluded. By default, Enve keeps image descriptions as text. Turn on **Save images offline** in the preview to download up to 24 public images from their original sites, with a limit of 24 MB per book.

The resulting book uses Enve's existing profile-specific file import pipeline and works with the normal reader, reading progress, and text-to-speech. Choosing Done from the library import shows the device library with content filters and search cleared. Single pages and partial stories are snapshots. For serials, choose **Whole story** and enable **Follow for new chapters**.

Direct supported ebook-file links use the existing file import pipeline. HTTP downloads use an ephemeral URLSession rather than the browser's authenticated cookies. A plain text webpage can also be converted into an EPUB. Audio, arbitrary attachments, and protected file downloads are outside this flow.

## Following a serial

Open a public AO3 work, a Royal Road fiction page, or a SpaceBattles or Sufficient Velocity thread with reader-mode threadmarks. Preview the complete story. To keep a Royal Road book imported earlier by Enve, tap **Find a saved copy** and select it before importing. Only compatible copies with matching chapters qualify.

**Library → Add books → Story updates** lists followed stories and feeds. Enve checks due stories when the profile becomes active, normally every six hours. You can also check manually. The badge counts new chapters and pending posts. Stopping updates keeps the local book and its annotations.

The **Recently updated** shelf opens Story updates. Use **Unread only** to narrow the list or **First unread** to jump to the earliest unread chapter in reading order. Opening the book normally resumes your saved place. The contents list marks new chapters. Reading one clears its badge without clearing later chapters.

Enve checks for new chapters when the profile becomes active. In Story updates you can also enable background checks and notifications. iOS decides when background work runs. **Check for edits** shows proposed changes before you apply them. **Earlier chapter versions** shows up to five saved versions of a replaced chapter on this device.

Automatic checks append new chapters. For a revised or reordered serial, close the reader and choose **Check for edits**. Enve downloads the whole chapter list and compares each chapter by its source ID. A missing chapter or incomplete download stops the update. If Enve can't locate a saved passage confidently, it keeps that chapter's earlier text and reports it in the update summary.

Enve keeps the same local book and chapter paths, even when chapters move. It uses the selected passage and nearby words to move saved positions, bookmarks, highlights and notes within edited text. **Restore previous copy** recovers the version saved before the latest full revision or manual chapter addition. A restore stops if it would leave a saved location without its chapter or passage.

## Feeds and text

**Follow a feed** accepts an RSS or Atom address or a page that advertises one. Filter posts by title and review pending items in Updates. Append selected posts to one book, save a post separately, or dismiss it.

Choose **Paste text or open a file** for plain text, Markdown, HTML or a single [Still Reader](https://github.com/ZedOud/11reader-PWA) story JSON file. Review chapter boundaries, edit text and titles, split at paragraph breaks, merge, add, remove or reorder chapters. Save a new EPUB or append to a compatible Enve text book or followed story. Locally added chapters stay in the book during later source checks.

For PDFs, Enve uses the outline and selectable text where available. It uses on-device recognition on pages with little or no selectable text. Check the chapter preview for recognition errors, headings and columns before saving.

In web import, search Royal Road by title or open Trending or Rising Stars. Preview a story before importing it. Choose a chapter range to save an independent copy. Only a complete serial can follow future updates.

Use **Import list** for multiple links. Adding an AO3 chapter to the list imports the whole work. To save one chapter, use the link preview instead. Enve checks for duplicates, then imports one link at a time. After closing the app, resume the list to restart the first unfinished item. Finished books stay in the library.

## Story library tools

- Choose **Share by QR code** on both devices on the same Wi-Fi network. On the sender, choose **Send stories**, select one or more stories and decide whether to include notes. Leaving notes out also omits bookmarks and highlights carrying notes. The receiving device chooses **Receive stories**, scans the code and reviews the transfer before merging. Keep the sender open. The code gives access to the selected stories for three minutes or until transfer finishes. Treat it as private.
- **Manage stories** creates independent copies when you combine books, split volumes, clean recurring paragraphs or change metadata and covers. It also exports EPUBs, reviews duplicate storage and offers a recovery copy after library changes. Use a library backup to transfer reading records.
- **Story index** finds recurring names, places and terms up to your saved position. Categories are inferred. Expand a result for excerpts or save a pronunciation. Including unread text can reveal spoilers.
- **Notebook** searches across books, passages, bookmarks and notes saved in this profile. Tags stay on this device. Export Markdown saves the current search results.

## Backups and folder sync

Open **Add books → Import from link → Story library**. Close the reader before restoring or syncing. **Export library** writes a plain JSON file containing Enve web stories and text books, chapter text, reading locations, bookmarks, highlights, notes, pronunciation rules and subscriptions attached to those books. The file has a 96 MB limit. The backup includes supported text styles, links and illustration references. Original page layout, downloaded image files, chapter history, audiobooks and the rest of a server library are outside this format.

**Restore library** previews an Enve or Still Reader v1 backup before merging. Use this option for a whole library. Use **Restore library** even for one story if you want to keep progress and bookmarks. Importing JSON through **Text** creates an editable copy with chapters, supported formatting, links and illustration references. Image downloads are optional. Still Reader stores watch information separately from its normal export. If a backup includes the optional `watch` object from `still-reader-story-watch-v1`, Enve reconnects supported feeds and serials with matching post IDs. Check the subscription count in the preview.

To move between devices, choose the same private folder in each profile. Use a provider that offers a writable folder on both devices. Anyone with access to that folder can read your books and notes. Enve checks the folder on opening and when you choose **Sync now**. Wait for the provider to finish transferring files before switching devices. Each device keeps its two most recent snapshots. Disconnecting leaves those files in place.

Enve matches chapters by ID and checks saved passages against the surrounding words. When a revision is ambiguous, folder sync keeps the local story for review. Concurrent note edits can leave two copies. A conflicting reading position is saved as a bookmark.

**Sync review** shows conflicts and lets you restore individual marks removed by sync. A deletion can propagate only for a previously shared mark on a book still in the library. A newer edit takes precedence. Devices relay these removals for up to 120 days. Reading progress and whole-book deletions never propagate as removals. Keep a separate backup for older data.

## Reader tools

Use **Search downloaded books** in the Library to find passages in local EPUBs. In the reader, Contents offers recent places and copying the book or a range of chapters where permitted. Chapters sharing one spine item are grouped for copying. Use the speech controls to edit shared and book-specific pronunciations.

Save a named reading profile for the appearance and narration you use together. During speech you can stop after a paragraph or after one to five chapters. The timer counts EPUB reading-order files, which may differ from the printed chapters. For a linked audiobook, **Listen from this passage** asks Enve to locate the spoken text in the recording. Matching depends on the text and recording being aligned.

In **Pronunciations**, scan for recurring names on this device. Preview a suggestion and choose how it should sound. Each speech engine remembers its speed. Adjust the pause after sentences or ellipses, and choose how many passages a downloaded narrator prepares ahead. **Keep natural pitch** is available for narrators that change speed during audio playback.

## Implementation

- `WebStoryPageLoader` owns the session WebKit view, navigation, isolated-world extraction, cancellation, and load deadlines.
- `WebStoryExtraction` detects article content and Royal Road metadata and serializes a sanitized XHTML fragment using rendered visibility.
- `WebStoryImportService` prepares a preview, resolves chapter selection, fetches chapters serially, and owns temporary staging. Subsequent chapter fetches are paced. Failed or cancelled staging removes its output.
- `WebStoryEPUBBuilder` writes an EPUB 3 archive incrementally, with the uncompressed `mimetype` first, OPF metadata, navigation, NCX, and one XHTML document per chapter.
- `SourcesWebImportScreen` owns preview and browser interactions. `SourcesEngine.importFiles` commits the finished file to the current profile's local library.
- `WebStoryFollowService` schedules profile-specific checks. `WebStoryChapterReconciler` verifies the saved chapter order and `WebStoryRevisionCommitter` validates the staged package, swaps the file and rolls back on finalization failure.
- `WebStoryFollowTests` covers rescan and reopen with SwiftData, bookmarks, highlights, notes, foreign files, open readers and rollback. `WebImportFormatsTests` covers feeds, forum pages and text formats.

## Verification

`WebStoryImportTests` exercises URL validation, rendered Royal Road extraction, hidden ancestors, isolated JavaScript execution, paginated chapter ordering and deduplication, XHTML sanitization, EPUB structure, real Readium metadata extraction, chapter selection, and cancellation cleanup. `WebStoryImportUITests` serves an original two-chapter fixture over a local HTTP listener and exercises browser back/forward navigation, page preview, import, reader contents, rejection of an unavailable chapter, and validation with accessibility text in Paper mode.

On October 25, 2026, the iPhone Air simulator build passed. The complete AllTests plan passed with parallel testing disabled: **1,660 passed, 36 skipped, zero failures**. An earlier parallel run hit two authentication-test wait timeouts; both passed on the complete rerun. All **four fixture UI tests** passed. A separate live Royal Road test detected all **144 available chapters** of *New Life as a Max Level Archmage*, imported its first chapter, and opened the saved EPUB in Enve's reader. The signed device build succeeded and was installed on the connected iPhone 16 Pro without replacing its data. The existing `CloudKitSink.swift` Sendable warning remains; no new compiler warnings were introduced.

The live UI check is opt-in using `ENVE_WEB_IMPORT_LIVE_URL` in the test runner environment; `ENVE_WEB_IMPORT_LIVE_CHAPTER_COUNT` optionally asserts a known chapter count. It uses the public *New Life as a Max Level Archmage* example. These assertions must follow the site's current available chapters, since authors can add or remove them.

The automated fixtures contain original test prose, not downloaded stories. Live sites can change their markup, rate limits, or access requirements independently of these tests.

## References

- [ElevenReader content import](https://elevenlabs.io/docs/help-center/product/mobile-apps/elevenreader/how-do-i-add-content-to-elevenreader): pasting a link saves webpage content.
- [ElevenReader Chrome extension](https://elevenlabs.io/docs/help-center/product/mobile-apps/elevenreader/how-does-the-elevenreader-chrome-extension-work): can combine subsequent story chapters.
- [ElevenReader Open a webpage](https://elevenlabs.io/docs/help-center/product/mobile-apps/elevenreader/how-does-open-a-webpage-work): live webpage listening is separate from saving to the library.
- [Royal Road visibility issue](https://github.com/mozilla/readability/issues/984): hidden content must be removed using rendered visibility.

## Credits

The AO3 importer and web story tools adapt ideas from [Still Reader by ZedOud](https://github.com/ZedOud/11reader-PWA).
