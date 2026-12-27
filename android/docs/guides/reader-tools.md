# Reader tools

## Fonts and page turns

Settings → Home & appearance → Reader & custom fonts → Custom Fonts offers 32 curated Google Fonts families. Preview downloads one face; Download installs the available regular, bold, and italic faces. Installed fonts remain available offline. Nothing from this catalog is bundled in the APK. Users can still import their own TTF/OTF files.

EPUB Appearance and PDF Appearance include Standard and Page curl. Curl applies to EPUB edge taps/page keys and PDF arrows/page keys; native swipes retain the reader's existing motion. Scrolling, e-ink, reduced motion, and disabled system animations suppress curl. EPUB also respects Animate page turns. The selection is saved per profile.

The text-selection menu includes Translate and Wikipedia. Translation uses Android's translation action when available, with a browser fallback. Lookups send only the explicitly selected text after the user chooses the action.

## Downloading the next book

In Downloads, turn on **Keep next items offline** and choose the number of upcoming audiobooks. **Include ebooks** also saves available companion ebooks for those titles. Enve uses a linked ebook first and otherwise looks for an ebook on the same item. The current audiobook must already be downloaded. The setting is off by default. If the connection is unavailable or metered and cellular downloads are off, Enve checks again when an allowed connection returns while that book is open. Numbered series follow the same volume order as autoplay, including fractional volumes, within the current library and connection.

## Story Guide and returning to a book

Select a name in an EPUB and choose **Story Guide**. Open **Explore people, places and terms** to browse earlier passages by name, alias or category. **When they met** keeps the first meeting with details about the setting, time or activity. Later passages can add a relationship or an action such as a rescue or betrayal without replacing that meeting. Direct dialogue and repeated interactions can also appear with their source passages. A greeting alone does not create a link. Open a connection to check the original wording and chapter. The matching rules currently recognize English phrasing. Enve estimates categories from the language around names, so check the cited text if a label looks wrong. The guide runs locally.

**Where was I?** appears on Home for the featured in-progress book after three days away. It is also available from book details, the player menu and the Librarian. It shows excerpts from the last completed chapter and the text before your position. Audio excerpts require timed text. Without it, the player still offers a 30-second rewind. The guide uses completed sections when it cannot identify a precise page.

**Catch me up** uses the most recent action before your position. **Who was involved?** looks for named participants and what they did, while **Important details** looks for decisions, discoveries and consequences. **Open threads** quotes questions the book raises. The guide cannot guarantee that a question is still open. Asking about a previous book uses that entire book, including its ending.

Basic Local quotes the book directly. In the reader you can open a cited passage to check the wording. If a model returns invalid references or combines unsupported details, Enve can show excerpts instead. The matching rules work best with English text.

Rewinding hides later saved Librarian questions and answers. Older messages without a saved position become visible at the end of the book. Clearing the conversation also clears hidden messages.

## Imports, Calibre, and shortcuts

Android Open with and Share accept supported book files. Enve displays a review screen before copying selected files into the active profile's offline storage. EPUB and PDF readers use these copies without needing the original file or a server connection.

Add a source → Set up manually → Calibre prepares the server's OPDS address and opens the existing OPDS sign-in flow. This supports catalog browsing and book downloads; Calibre reading progress and library edits are not synced.

The launcher offers Read and Library shortcuts. Read resumes the profile's most recently opened ebook when available. Shortcut labels contain no book metadata, and profile access checks still apply.

## Web stories and updates

Choose **Add a source → Web story** and preview a public Archive of Our Own (AO3) work or chapter, a Royal Road fiction page, a SpaceBattles thread or a Sufficient Velocity thread. AO3 works that require sign-in or age confirmation are unavailable, even if you can read them in the browser.

An AO3 chapter link selects **This chapter**. To save a complete serial and receive updates, choose **Whole story** and enable **Follow for new chapters**. For an earlier Enve Royal Road import, use **Find a saved copy** to keep its existing library entry. Partial imports remain snapshots.

By default, Enve keeps image descriptions as text. Turn on **Save images offline** for a preview or a queue run to download up to 24 public images from their original sites, with a limit of 24 MB per book.

The **Recently updated** shelf opens Story updates. Use **Unread only** to narrow the list or **First unread** to jump to the earliest unread chapter in reading order. Opening the book normally resumes your saved place. The contents list marks new chapters. Reading one clears its badge without clearing later chapters.

Enve checks for new chapters when the profile becomes active. In Story updates you can also enable background checks and notifications. Android decides when background work runs. **Check for edits** shows proposed changes before you apply them. **Earlier versions** shows up to five saved versions of a replaced chapter on this device.

Automatic checks append new chapters. For a revised or reordered serial, close the reader and choose **Check for edits**. Enve downloads the whole chapter list and compares each chapter by its source ID. A missing chapter or incomplete download stops the update. If Enve can't locate a saved passage confidently, it keeps that chapter's earlier text and reports it in the update summary.

Enve keeps the same local book and chapter paths, even when chapters move. It uses the selected passage and nearby words to move saved positions, bookmarks, highlights and notes within edited text. **Restore previous copy** recovers the version saved before the latest full revision or manual chapter addition. A restore stops if it would leave a saved location without its chapter or passage.

For RSS or Atom, preview a feed address or a page advertising a feed. A direct feed starts with a linked article. Enable **Follow this site's feed** when saving it. Review later posts in Updates, append to the existing book, save separately or dismiss. You can filter posts by title.

Use **Text** to paste plain text, Markdown or HTML, open a file or import a single [Still Reader](https://github.com/ZedOud/11reader-PWA) story JSON export. Review chapter boundaries, edit text and titles, split at paragraph breaks, merge, add, remove or reorder chapters. Save a new EPUB or append to a compatible Enve text book or followed story. Locally added chapters stay in the book during later source checks.

Android 15 and later can extract an existing PDF text layer. Enve can also read scanned pages on device using Latin-script recognition. On older Android versions it uses recognition for the entire PDF. Check the chapter preview for recognition errors, headings and columns before saving.

In web import, search Royal Road by title or open Trending or Rising Stars. Preview a story before importing it. Choose a chapter range to save an independent copy. Only a complete serial can follow future updates.

Use **Queue** for multiple links. Queuing an AO3 chapter imports the whole work. To save one chapter, use the link preview instead. Enve checks for duplicates, then imports one link at a time. After closing the app, resume the list to restart the first unfinished item. Finished books stay in the library.

## Story library tools

- Choose **Share by QR code** on both devices on the same Wi-Fi network. On the sender, choose **Send stories**, select one or more stories and decide whether to include notes. Leaving notes out also omits bookmarks and highlights carrying notes. The receiving device chooses **Receive stories**, scans the code and reviews the transfer before merging. Keep the sender open. The code gives access to the selected stories for three minutes or until transfer finishes. Treat it as private.
- **Manage stories** creates independent copies when you combine books, split volumes, clean recurring paragraphs or change metadata and covers. It also exports EPUBs, reviews duplicate storage and offers a recovery copy after library changes. Use a library backup to transfer reading records.
- **Story index** finds recurring names, places and terms up to your saved position. Categories are inferred. Expand a result for excerpts or save a pronunciation. Including unread text can reveal spoilers.
- **Notebook** searches across books, passages, bookmarks and notes saved in this profile. Tags stay on this device. Export Markdown saves the current search results.

## Backups and folder sync

Open **Add a source → Web story → Story library**. Close the reader before restoring or syncing. **Export library** writes a plain JSON file containing Enve web stories and text books, chapter text, reading locations, bookmarks, highlights, notes, pronunciation rules and subscriptions attached to those books. The file has a 96 MB limit. The backup includes supported text styles, links and illustration references. Original page layout, downloaded image files, chapter history, audiobooks and the rest of a server library are outside this format.

**Restore library** previews an Enve or Still Reader v1 backup before merging. Use this option for a whole library. Use **Restore library** even for one story if you want to keep progress and bookmarks. Importing JSON through **Text** creates an editable copy with chapters, supported formatting, links and illustration references. Image downloads are optional. Still Reader stores watch information separately from its normal export. If a backup includes the optional `watch` object from `still-reader-story-watch-v1`, Enve reconnects supported feeds and serials with matching post IDs. Check the subscription count in the preview.

To move between devices, choose the same private folder in each profile. Use a provider that offers a writable folder on both devices. Anyone with access to that folder can read your books and notes. Enve checks the folder on opening and when you choose **Sync now**. Wait for the provider to finish transferring files before switching devices. Each device keeps its two most recent snapshots. Disconnecting leaves those files in place.

Enve matches chapters by ID and checks saved passages against the surrounding words. When a revision is ambiguous, folder sync keeps the local story for review. Concurrent note edits can leave two copies. A conflicting reading position is saved as a bookmark.

**Sync review** shows conflicts and lets you restore individual marks removed by sync. A deletion can propagate only for a previously shared mark on a book still in the library. A newer edit takes precedence. Devices relay these removals for up to 120 days. Reading progress and whole-book deletions never propagate as removals. Keep a separate backup for older data.

## Reading and speech

The reader menu includes **Recent places**, **Search downloads** and **Copy text**. Use recent places to return after jumping. Search local books and open matching passages. For books that allow copying, choose the whole book or a range of chapters. Chapters sharing a spine file are grouped. Large selections may require a smaller range to fit the Android clipboard.

Open **Pronunciations** in speech controls to edit shared or book-specific rules. Speech substitutions leave book text and annotation locations intact.

Save a named reading profile for the appearance and narration you use together. During speech you can stop after a paragraph or after one to five chapters. The timer counts EPUB reading-order files, which may differ from the printed chapters. For a linked audiobook, **Listen from this passage** asks Enve to locate the spoken text in the recording. Matching depends on the text and recording being aligned.

In **Pronunciations**, scan for recurring names on this device. Preview a suggestion and choose how it should sound. Each speech engine remembers its speed. Adjust the pause after sentences or ellipses, and choose how many passages a downloaded narrator prepares ahead. **Keep natural pitch** is available for narrators that change speed during audio playback.

## Highlights and Readwise

Annotation exports share actual files in Markdown, text, CSV, JSON, HTML, Web Annotation JSON, or PDF. PDF exports wrap text across pages. Exported files are temporary copies; sharing does not change annotations.

Readwise supports a profile-specific API token, connection validation, an export preview, and explicit confirmation. Users may export all books or one book. Successful exports retain remote IDs and content fingerprints so retries skip unchanged highlights and update edited notes. Cancellation retains completed receipts. A lost create response is reconciled before retrying the update.

Highlights exceeding Readwise's 8,191-character limit are skipped with an explanation. No real account data is sent until the user confirms the preview. Tokens stay in the credential vault; the Readwise client does not follow redirects or log request contents.

## Goals and recaps

Journal supports a daily ebook-reading goal from 1 to 240 minutes. Listening time is excluded from that goal. Goals are disabled until configured and saved per profile.

Journal → Recaps offers month/year selection, reading/listening totals, active days, sessions, top books, authors, and narrators where metadata exists. Users can share text or a PNG card. Figures use locally retained session history and the current timezone. The existing history facade returns up to 1,000 recent sessions, so older periods can be incomplete. Completion dates are unavailable; recaps do not invent finished-book counts.

## Kavita covers

The catalog requests the appropriate series, volume, or chapter cover, including locked custom series artwork for standalone items. Known modification timestamps version the image cache. When Kavita supplies no timestamp, the revision stays stable during ordinary reads and changes on an explicit library refresh. This avoids downloading unchanged covers on every home-screen read while allowing replacement artwork to refresh.

Current servers use authenticated image requests. Older servers that require an image API key use an in-memory account-key fallback. Persisted catalog URLs contain no credentials.

## Verification

Debug and minified release builds, core/engine/Hearth/app unit tests, and the `com.enve.app.cloud` instrumented suite cover this batch. Device checks used a Pixel 7a with synthetic local books: EPUB/PDF import, EPUB artwork, font preview/download/application/offline reading, goals, month/year recaps and image sharing, forward/backward page curl, restored PDF position, translation, Calibre setup, and the Library launcher shortcut.

The instrumented suite checks legacy Kavita cover authentication, replacement artwork and disk-cache reuse, multipage PDF exports, recap PNG generation, Readwise confirmation/cancellation, incoming intent handling, and curl rendering. Readwise uses a fake facade or mock server in tests; no real account highlights were exported. Live Calibre catalog access and custom artwork on a real Kavita server remain integration checks before release.

API references: [Readwise](https://readwise.io/api_deets), [Calibre Content server](https://manual.calibre-ebook.com/server.html), [Google Fonts source](https://github.com/google/fonts), [Android translation action](https://developer.android.com/reference/android/content/Intent#ACTION_TRANSLATE), and [Kavita source](https://github.com/Kareadita/Kavita).

## Credits

The AO3 importer and web story tools adapt ideas from [Still Reader by ZedOud](https://github.com/ZedOud/11reader-PWA).
