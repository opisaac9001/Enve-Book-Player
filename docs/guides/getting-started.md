# Getting started

Enve plays books from your own files and the services you connect. You do not need an Enve account or a subscription. Books and server hosting are not included.

## Install

- **iPhone and iPad:** install from the [App Store](https://apps.apple.com/us/app/enve-book-player/id6757518773). Requires iOS / iPadOS 17 or later.
- **Android:** install from [Google Play](https://play.google.com/store/apps/details?id=com.enve.app), or download the signed APK from the [latest GitHub release](https://github.com/opisaac9001/Enve-Book-Player/releases/latest). Requires Android 8.0 or later.

For direct APK installation, open the release's **Assets**, download the `.apk`, and open it on your Android device. Android may ask you to allow installation from the browser or file manager you used. The release also includes matching source and checksums. Store and GitHub versions may differ; read the notes for your installed version.

## Add a server

1. Open **Library** and choose **Add a source** using the plus button.
2. Enter your server address or choose the provider. Use an address reachable from this device, including the correct scheme, port, and any reverse-proxy path.
3. Sign in using the method offered by that provider. Your server's account and permissions determine which libraries you can access.
4. Choose the libraries you want and let the initial library load finish.
5. Open a book and choose **Read** or **Listen**, depending on its available formats.

You can add more than one source. Use the source and library filters to narrow the combined library. Large libraries can take longer to load initially.

See [server setup](https://envemedia.com/docs/servers.html) for provider-specific steps. For browser login or self-hosted single sign-on, use the exact callback values in the [OIDC guide](oidc.md).

## Start with local files

Choose the local-file import option in **Add a source**, then select your books using the system file picker. Start with an EPUB or PDF for reading, or an M4B or MP3 audiobook. Keep the original files somewhere safe.

Local books do not require a server. Importing a title on another device does not automatically link its progress; cross-device sync depends on a configured service and compatible book matching. See the [local-file guide](https://envemedia.com/books/local-files/) for the full workflow.

## Download before going offline

Open the book's details and choose **Download** or **Download for offline**. Wait for the download to finish, then open the book once without a network connection to confirm it is ready.

A visible cover or cached library entry does not mean the book itself is downloaded. Downloads depend on the provider's permissions, the available format, and free space. See [downloads](https://envemedia.com/docs/downloads.html) for queue and storage controls.

## Sort books in a folder

Open an author, narrator, genre, or series and choose **Filter & Sort**. Add **Publication date** and select **Descending** for newest releases first. If you add a second sort, it breaks ties. Use the arrows to change priority. **Reset folder settings** restores the original order, including reading order for a series.

**Publication date** uses the year when a full date is unavailable. Refresh your Grimmory library to pick up full dates for previously synced books. **Recently Added** uses the catalog date. **Download date** uses the local copy on this device. Books with no known date appear last. Choose **Downloaded** under Status to see only offline books.

Each profile remembers these choices separately for each kind of folder. Sorting one author applies to other authors and leaves the main library and series order unchanged.

## Keep your place

Server-backed progress sync uses the connected provider where supported. Optional integrations such as KOReader/KOSync and Hardcover need their own configuration; iCloud sync is available on Apple devices. Progress, bookmarks, and annotations have different support across providers.

If devices disagree, check the active profile, source, edition, and last successful sync before changing the saved position. Follow the [sync guide](https://envemedia.com/docs/sync.html) for your service.

## Make it yours

- Adjust playback speed, skip intervals, sleep timer, and chapter controls in the player.
- Use the reader's typography and layout controls to change how an ebook looks.
- Organize books into collections and use the Journal for reading and listening history.
- On supported Android e-readers, use e-ink mode for high contrast and reduced animation.
- Moving devices? Follow [Backup and transfer](backup-and-transfer.md).

See [platform availability](platforms.md) for device-dependent features, or [Support](../../SUPPORT.md) if something is not working.
