# Enve Book Player for Android

Enve is a native Android audiobook and ebook player for local libraries and self-hosted media servers. It supports Audiobookshelf, Plex, BookOrbit, Silo, Storyteller, Komga, Grimmory, Jellyfin, Emby, Kavita, OPDS, WebDAV, SMB, and local files.

The app includes audiobook playback, a Readium and Foliate based reader, downloads, progress sync, Chromecast playback, reading statistics, annotations, StoryAlign read-along generation, and an e-ink mode.

## Requirements

- Android Studio with JDK 21 (also used by CI)
- Android SDK 36.1
- Android NDK 27.2.12479018
- Android 8.0 or newer

## Building

Clone the repository with its Foliate submodule:

```sh
git clone --recurse-submodules https://github.com/opisaac9001/Enve-Book-Player.git
cd Enve-Book-Player/android
```

Build the debug APK:

```sh
./gradlew :app:assembleDebug
```

Run the unit tests and the minified release build:

```sh
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

The release build is unsigned unless all four release-signing environment variables are set:

```sh
ENVE_RELEASE_KEYSTORE_FILE=/path/to/keystore \
ENVE_RELEASE_STORE_PASSWORD=... \
ENVE_RELEASE_KEY_ALIAS=... \
ENVE_RELEASE_KEY_PASSWORD=... \
./gradlew :app:assembleRelease
```

Never commit a keystore, signing password, server credential, private URL, downloaded book, or diagnostic export. The manual `Signed APK` GitHub Actions workflow builds an existing version tag, verifies the signed APK, and attaches it and its SHA-256 checksum to a draft GitHub release. Publish that draft only after completing `docs/release/production-checklist.md` and closing the binary-distribution gates in `docs/legal/THIRD_PARTY_AUDIT.md`.

## Android Auto with a GitHub APK

Android Auto hides apps that weren't installed from Google Play until unknown sources are allowed. Media controls still work, but opening Enve from the car shows it on the phone instead. In Android Auto's settings, tap **Version** about 10 times, then open **⋮ → Developer settings** and turn on **Unknown sources**. Settings → Playback & audio in Enve links to Android Auto's settings when the app wasn't installed from Play.

## Repository layout

- `app/` contains the Android application shell and reader activities.
- `core/` contains shared models, persistence, credentials, and network infrastructure.
- `engine-api/` defines the backend facades available to the UI.
- `engine/` contains playback, reader, sync, download, and backend implementations.
- `hearth-ui/` contains the Compose UI and depends only on `core` and `engine-api`.
- Provider modules such as `audiobookshelf/`, `komga/`, `plex/`, and `storyteller/` own their provider integrations.
- `ThirdParty/` contains vendored upstream source.
- `BuildSupport/` contains reproducible build inputs and provenance.
- `docs/` contains architecture, testing, and release notes.

See [DEVELOPMENT.md](DEVELOPMENT.md) for setup and architecture details. Read [CONTRIBUTING.md](CONTRIBUTING.md) before submitting a change. Automated coding tools must follow [AGENTS.md](AGENTS.md) and [AI_POLICY.md](AI_POLICY.md).

## License

Enve's original source is free and open-source software under the [GNU Affero General Public License v3.0 only](LICENSE.md) (`AGPL-3.0-only`). Commercial use and paid redistribution are permitted, provided the AGPL's source-disclosure, notice, and reciprocal-licensing requirements are met.

Third-party components remain under their respective licenses. Redistributions must retain [NOTICE.md](NOTICE.md), [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md), and the license files shipped with vendored components. The [third-party audit](docs/legal/THIRD_PARTY_AUDIT.md) lists requirements that must be resolved before distributing an APK or app bundle.
