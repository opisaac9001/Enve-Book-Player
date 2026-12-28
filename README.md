<p align="center">
  <img src="./screenshots/enve-book-player.svg" alt="Enve Book Player" width="120">
</p>

<h1 align="center">Enve Book Player</h1>

<p align="center">
  Your books. Your library.<br>
  Audiobooks, ebooks, comics, and podcasts together on iPhone, iPad, and Android.
</p>

<p align="center">
  <a href="https://apps.apple.com/us/app/enve-book-player/id6757518773"><img src="https://img.shields.io/badge/iOS-App%20Store-F5921A?style=for-the-badge&logo=apple&logoColor=white" alt="Download on the App Store"></a>
  <a href="https://play.google.com/store/apps/details?id=com.enve.app"><img src="https://img.shields.io/badge/Android-Google%20Play-3DDC84?style=for-the-badge&logo=googleplay&logoColor=white" alt="Get it on Google Play"></a>
  <a href="https://github.com/opisaac9001/Enve-Book-Player/releases/latest"><img src="https://img.shields.io/github/v/release/opisaac9001/Enve-Book-Player?style=for-the-badge&label=Android%20APK&color=F5921A" alt="Latest Android APK release"></a>
  <a href="./LICENSE.md"><img src="https://img.shields.io/badge/license-AGPL--3.0--only-663399?style=for-the-badge" alt="AGPL-3.0-only license"></a>
</p>

<p align="center">
  <a href="#screenshots">Screenshots</a> ·
  <a href="./docs/guides/getting-started.md">Get started</a> ·
  <a href="./docs/README.md">Documentation</a> ·
  <a href="./CHANGELOG.md">Changelog</a> ·
  <a href="./SUPPORT.md">Help</a>
</p>

Connect the servers you already run or import your own files. Enve is free, with no subscription, advertising, or analytics. You do not need an Enve account to read or listen. Optional tips support development without unlocking features.

This is the public source repository for both native apps: [Swift and SwiftUI on iOS](ios/), and [Kotlin and Compose on Android](android/). Enve does not include books; bring your own media or connect a supported library.

## Get the app

| Device | Download | Requirements |
| --- | --- | --- |
| iPhone and iPad | [App Store](https://apps.apple.com/us/app/enve-book-player/id6757518773) | iOS / iPadOS 17 or later |
| Android phones, tablets, and e-readers | [Google Play](https://play.google.com/store/apps/details?id=com.enve.app) | Android 8.0 or later |
| Android, direct installation | [Latest GitHub release](https://github.com/opisaac9001/Enve-Book-Player/releases/latest) | Signed APK, corresponding source, and SHA-256 checksums |
| Android nightly | [GitHub prereleases](https://github.com/opisaac9001/Enve-Book-Player/releases?q=android-nightly) | [Enve Nightly](android/docs/release/android-nightlies.md) installs alongside stable and keeps its own library. |

Store rollouts and GitHub APKs can differ. Check the release notes for the version you install.

## Screenshots

Real app captures from the [Enve website](https://envemedia.com/books/). Themes and controls vary by platform and release. Select an image to view it at full size.

### iPhone

<p align="center">
  <a href="./screenshots/ios/home.webp"><img src="./screenshots/ios/home.webp" alt="iPhone Hearth home with the current audiobook and Today's Stack" width="240"></a>
  <a href="./screenshots/ios/library.webp"><img src="./screenshots/ios/library.webp" alt="iPhone library with source, shelf, and media filters" width="240"></a>
  <a href="./screenshots/ios/now-playing.webp"><img src="./screenshots/ios/now-playing.webp" alt="iPhone audiobook player with book and chapter progress" width="240"></a>
</p>

<p align="center"><em>Hearth · Library · Now playing</em></p>

### Android

<p align="center">
  <a href="./screenshots/android/home.webp"><img src="./screenshots/android/home.webp" alt="Android Hearth home with continue listening and recent books" width="240"></a>
  <a href="./screenshots/android/library.webp"><img src="./screenshots/android/library.webp" alt="Android library with shelves, source filters, and book covers" width="240"></a>
  <a href="./screenshots/android/now-playing.webp"><img src="./screenshots/android/now-playing.webp" alt="Android audiobook player with speed, sleep timer, chapters, and bookmarks" width="240"></a>
</p>

<p align="center"><em>Hearth · Library · Now playing</em></p>

### Android e-ink

<p align="center">
  <a href="./screenshots/android/eink-library.webp"><img src="./screenshots/android/eink-library.webp" alt="High-contrast e-ink library with a compact book list" width="280"></a>
  <a href="./screenshots/android/eink-reader.webp"><img src="./screenshots/android/eink-reader.webp" alt="E-ink EPUB reader with contents, bookmarks, notes, and read-aloud controls" width="280"></a>
</p>

[See the full gallery](screenshots/README.md), including book details, the iPhone reader, and both reading journals.

## Read and listen your way

| Feature | What you can do |
| --- | --- |
| Audiobooks and podcasts | Stream or download, navigate chapters, build a queue, adjust speed, add bookmarks, and set a sleep timer. |
| Ebooks and comics | Read EPUBs, PDFs, and comics; adjust reading controls, highlight passages, and keep notes. Format support depends on the source and platform. |
| A combined library | Browse multiple sources, filter by library and media type, organize collections, and bring related editions together. |
| Progress and sync | Keep your place with supported servers and optional services such as KOReader/KOSync and Hardcover. iOS also supports iCloud sync. |
| Read along | Follow synchronized text and narration in compatible books. Alignment and local processing requirements vary by platform and device. |
| Profiles and journal | Keep readers' settings and history separate, and track reading, listening, goals, and completed books. |
| Settings transfer | Move supported settings and sources between iOS and Android over the same Wi-Fi, or use an encrypted backup file. [Transfer guide](docs/guides/backup-and-transfer.md). |

The apps have different release schedules and platform integrations. iOS includes CarPlay, AirPlay, and an Apple Watch companion; Android includes a dedicated e-ink mode. See [platforms and availability](docs/guides/platforms.md) before choosing a device for a particular feature.

The source also includes [Book Clubs and a self-hosted server](ios/BookClubsServer/README.md) for reading plans, discussions, and polls. Adult profiles on iOS can connect a server from Settings → Book Clubs. Android builds use the Clubs service URL configured at build time.

## Connect your library

| Source type | Integrations |
| --- | --- |
| Audiobook and media servers | Audiobookshelf, Plex, Jellyfin, Emby, Storyteller, Grimmory, BookOrbit, Silo |
| Ebook and comic catalogs | Komga, Kavita, OPDS |
| Files and feeds | Local files, WebDAV, SMB, RSS podcasts |
| Cloud and debrid services | Premiumize, Real-Debrid, TorBox |

A connection does not imply that every provider can sync every format or annotation. Server version, account permissions, media format, and platform determine what is available. Start with the [server setup guide](https://envemedia.com/docs/servers.html) and the [OIDC / SSO guide](docs/guides/oidc.md) for browser sign-in and callback configuration.

Optional iOS Google Drive, Dropbox, and OneDrive integrations require developer-owned OAuth configuration in source builds. Their public sign-in availability depends on provider approval and the distributed build; see [cloud import setup](ios/docs/reference/cloud-drive-import.md) and [OneDrive setup](ios/docs/reference/onedrive.md).

## Documentation

| I want to… | Start here |
| --- | --- |
| Add my first book or server | [Getting started](docs/guides/getting-started.md) |
| Move to another device | [Backup and settings transfer](docs/guides/backup-and-transfer.md) |
| Compare platforms and companion apps | [Platforms and availability](docs/guides/platforms.md) |
| Configure self-hosted login | [OIDC, SSO, and browser sign-in](docs/guides/oidc.md) |
| Learn playback, reading, downloads, or sync | [User guides](https://envemedia.com/docs/) |
| Build or contribute | [Documentation index](docs/README.md) · [Contributing](CONTRIBUTING.md) |
| Get help or report a bug | [Support](SUPPORT.md) |

## Build from source

Clone both platforms and their submodules:

```sh
git clone --recurse-submodules https://github.com/opisaac9001/Enve-Book-Player.git
cd Enve-Book-Player
```

### iOS and iPadOS

Use an Apple-silicon Mac and Xcode 26.4 or newer. Duo-specific SDK APIs require Xcode 27.1; the deployment target remains iOS 17.

```sh
cd ios
open enve.xcodeproj
```

Resolve Swift packages and build the `enve` scheme for an Apple-silicon iOS Simulator. Device builds require your own development team, identifiers, and entitlements. Follow [iOS development](ios/DEVELOPMENT.md) for command-line builds, signing, optional OAuth configuration, and the `AllTests` plan.

### Android

Use Android Studio, JDK 21, Android SDK 36.1, and NDK 27.2.12479018.

```sh
cd android
./gradlew :app:assembleDebug
```

Run that `cd` from the repository root. The APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`. Release builds require your own signing configuration. Follow [Android development](android/DEVELOPMENT.md) for tests, device installation, module boundaries, and Wear OS builds.

### Repository map and verification

| Directory | Contents | Development guide |
| --- | --- | --- |
| [`ios/`](ios/) | iOS/iPadOS app, Watch companion, widgets, tvOS target | [iOS development](ios/DEVELOPMENT.md) |
| [`android/`](android/) | Android app and Wear OS target | [Android development](android/DEVELOPMENT.md) |
| [`ios/BookClubsServer/`](ios/BookClubsServer/) | Optional shared Book Clubs server and browser client | [Server setup and protocol](ios/BookClubsServer/README.md) |
| [`docs/`](docs/) | User guides and shared contributor documentation | [Documentation index](docs/README.md) |
| [`screenshots/`](screenshots/) | Public screenshot gallery and image sources | [Gallery](screenshots/README.md) |

[iOS CI](https://github.com/opisaac9001/Enve-Book-Player/actions/workflows/ios.yml) checks provenance and runs the simulator test plan. [Android CI](https://github.com/opisaac9001/Enve-Book-Player/actions/workflows/android.yml) checks provenance, runs app unit tests and builds debug and release APKs. Neither workflow replaces full local builds, tests, and device verification.

### Which branch should I use?

| Branch | Use it for |
| --- | --- |
| [`main`](https://github.com/opisaac9001/Enve-Book-Player/tree/main) | Default branch and stable source. Use [Releases](https://github.com/opisaac9001/Enve-Book-Player/releases) for signed APKs and version tags. |
| [`develop`](https://github.com/opisaac9001/Enve-Book-Player/tree/develop) | Day-to-day work. Start here and open feature and fix pull requests here. |
| [`nightly`](https://github.com/opisaac9001/Enve-Book-Player/tree/nightly) | Test builds. Only the [nightly workflow](https://github.com/opisaac9001/Enve-Book-Player/actions/workflows/nightly.yml) advances this branch after all three checks pass on `develop`. |

See [contributing](CONTRIBUTING.md) for setup and the [release guide](docs/publishing/public-source-release.md) for test builds and update compatibility.

## Contributing and support

Focused bug fixes, accessibility improvements, provider work, documentation, and screenshots are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) and the owning platform's development guide before changing code.

Use [Issues](https://github.com/opisaac9001/Enve-Book-Player/issues) for reproducible bugs, [Discussions](https://github.com/opisaac9001/Enve-Book-Player/discussions) for questions and proposals, and [Discord](https://discord.gg/Hw4nmXRehb) for the community. [SUPPORT.md](SUPPORT.md) explains what to include in a report. Report vulnerabilities privately through [SECURITY.md](SECURITY.md).

[Support development on Buy Me a Coffee](https://buymeacoffee.com/envebookplayer).

<details>
<summary><strong>Acknowledgements and community thanks</strong></summary>

## Acknowledgements

Enve would not exist in its current form without the open-source reading, audiobook, comic, and self-hosting communities.

The projects below have been especially valuable as foundations, API and protocol references, implementation examples, and sources of design inspiration. Enve is an independent project and is not affiliated with or endorsed by these projects.

### Open-source projects

#### Core reading and alignment technology

- [Readium Swift Toolkit](https://github.com/readium/swift-toolkit) and [Readium Kotlin Toolkit](https://github.com/readium/kotlin-toolkit) — the foundations of Enve's EPUB reading support.
- [Foliate JS](https://github.com/johnfactotum/foliate-js) — an invaluable reading engine and reference for modern ebook behavior.
- [StoryAlign](https://codeberg.org/richwaters/StoryAlign) — the technology behind Enve's local audiobook and ebook alignment features.

#### Servers, protocols, and integrations

- [Audiobookshelf](https://github.com/advplyr/audiobookshelf) and the [Audiobookshelf mobile app](https://github.com/advplyr/audiobookshelf-app) — essential references for audiobook libraries, playback, progress synchronization, and the Audiobookshelf API.
- [Storyteller](https://gitlab.com/storyteller-platform/storyteller) — for pioneering aligned ebook and audiobook experiences and providing the ecosystem behind Enve's read-aloud support.
- [Grimmory](https://github.com/grimmory-tools/grimmory) — for its ebook and audiobook server, its source, and the help provided by its community and developers.
- [Komga](https://github.com/gotson/komga) and [Komelia](https://github.com/Snd-R/Komelia) — important references for comic, manga, and ebook library integration.
- [Kavita](https://github.com/Kareadita/Kavita) and [BookOrbit](https://github.com/bookorbit/bookorbit) — for their open APIs and work in self-hosted book libraries.
- [KOReader](https://github.com/koreader/koreader), [KOReader Sync Server](https://github.com/koreader/koreader-sync-server), and [ABS–KOReader Sync Bridge](https://github.com/cporcellijr/abs-kosync-bridge) — invaluable references for cross-device reading-position synchronization.

#### Reader and player inspiration

- [Silveran Reader](https://github.com/kyonifer/Silveran-Reader) — for its Storyteller integration and aligned reading work across Apple platforms.
- [AudioBooth](https://github.com/AudioBooth/AudioBooth) — for additional perspective on native audiobook playback.
- [Thorium Reader](https://github.com/edrlab/thorium-reader) — for its ideas and examples of modern reading experiences.

Thank you to every developer and contributor behind these projects for making your work available to learn from.

### Community contributors

#### Still Reader imports

Thank you to [@ZedOud](https://github.com/ZedOud), co-author of Enve’s [Still Reader](https://github.com/ZedOud/11reader-PWA) import support on iOS and Android.

#### First Movers

A special thank-you to Enve's First Movers—the original members who joined the Discord early and supported the project from the beginning:

`bobdole_04`, `cowcorner183`, `dacmcbibs`, `donutking1`, `dscab00se07`, `islandbayboy.`, `jacobevans`, `leram84`, `luxorator`, `mjolbat`, `quantumpete`, `pozzy77.`, `queenofravens`, `rhino4293`, `sipko13`, `sirataxero`, and `wrzatko`.

Thank you for believing in Enve while it was still taking shape.

#### Testing and feedback

Thank you to the community members who have repeatedly tested early builds, reproduced difficult bugs, shared recordings and screenshots, explained their workflows, suggested features, and patiently retested fixes:

`bgetsios`, `charlieeee6368`, `darkpixx`, `dhfisher_`, `erictb`, `kirk6893`, `luckyandlee`, `m3enzo`, `originalme8`, `oublic`, `tim3615`, and `tsfxpro`.

Your feedback has directly helped shape Enve on both iOS and Android. Thank you as well to everyone else who has reported an issue, answered a question, tested a release, or shared an idea—the app is better because of you.

#### Friends from other projects

Special thanks to **Ally**, a moderator in the Grimmory community, for being consistently generous with guidance and help.

Thank you also to **kyonifer** and **smoores** from the Storyteller community for patiently answering questions and sharing their knowledge. They may not be Enve users, but their help has made Enve's Storyteller and read-aloud support better.

### Financial supporters

Enve is especially grateful to its financial supporters:

- `colleen`
- `Beleval`
- `leram84`

Thank you for directly supporting Enve's continued development.

</details>

## License

Enve's original source is free and open-source software under the [GNU Affero General Public License v3.0 only](LICENSE.md) (`AGPL-3.0-only`). Commercial use and paid redistribution are permitted, provided the AGPL's source-disclosure, notice, and reciprocal-licensing requirements are met.

[Third-party notices](THIRD_PARTY_NOTICES.md) list the licenses and attribution requirements for dependencies, bundled resources, and provider artwork. They are legal notices for redistribution, not additional setup instructions.
