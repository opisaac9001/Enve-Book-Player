# Platforms and availability

Enve has two native apps with separate release schedules. A feature in the source tree may arrive in a store build later. Check the [App Store](https://apps.apple.com/us/app/enve-book-player/id6757518773), [Google Play](https://play.google.com/store/apps/details?id=com.enve.app), or your [GitHub release notes](https://github.com/opisaac9001/Enve-Book-Player/releases) for the edition you install.

## Phone and tablet apps

| Area | iOS / iPadOS | Android |
| --- | --- | --- |
| Minimum version | iOS / iPadOS 17 | Android 8.0 / API 26 |
| Interface | SwiftUI with iPhone and iPad layouts | Jetpack Compose for phones, tablets, and e-readers |
| Library | Local files and multiple self-hosted sources | Local files and multiple self-hosted sources |
| Reading and listening | Audiobooks, EPUB, PDF, comics, podcasts, offline downloads | Audiobooks, EPUB, PDF, comics, podcasts, offline downloads |
| Sync | Supported providers, optional integrations, and iCloud | Supported providers and optional integrations |
| Platform integration | CarPlay, AirPlay, widgets, Apple Watch companion | Android Auto, media notifications, widgets, and e-ink controls |
| E-ink | No dedicated e-ink device target | Dedicated high-contrast mode and reduced animation; hardware controls vary by device |
| Source build | Apple-silicon Mac, Xcode 26.4+; Duo APIs need Xcode 27.1 | Android Studio, JDK 21, SDK 36.1, NDK 27.2.12479018 |

The shared source list is in the [main README](../../README.md#connect-your-library). Availability of a provider does not guarantee identical progress, annotations, downloads, or administration features on both platforms.

## Features with additional requirements

**Read-along and local processing.** Compatible text and narration are required for synchronized reading. iOS StoryAlign requires iOS 26 and supported hardware. Downloadable voices and local AI features have their own device, OS, model, and storage requirements. Ordinary reading and playback do not require those features.

**Cloud imports.** Optional iOS Google Drive, Dropbox, and OneDrive connections need OAuth configuration in source builds. Provider verification and client configuration determine public sign-in availability. See [cloud import setup](../../ios/docs/reference/cloud-drive-import.md) and [OneDrive](../../ios/docs/reference/onedrive.md).

**Backup and transfer.** Recent source snapshots support moving settings and connections between iOS and Android with a QR code, a six-digit code, or an encrypted file. Both devices need a build containing the feature. See [Backup and transfer](backup-and-transfer.md).

**Book Clubs.** The repository includes native clients and an optional [self-hosted server and browser app](../../ios/BookClubsServer/README.md). On iOS, adult profiles can connect one or more servers in Settings → Book Clubs. Android enables Clubs when the build has a configured service URL. Clubs profiles and shared discussion data live on that chosen service. They are separate from using Enve for ordinary local reading or listening.

## Companion targets

| Target | Status and scope |
| --- | --- |
| Apple Watch | Companion target in `ios/EnveWatch/`; phone and watch behavior are verified separately. The App Store listing includes Apple Watch. |
| tvOS | Source target in `ios/enve-tvOS/`. Its presence in this repository does not announce a separate public TV release. |
| Wear OS | Development target in `android/wear/`, minimum API 30. See the [Wear OS scope and release gates](../../android/docs/architecture/wear.md); it is not a public watch release. |
| Android Auto | Installation source affects visibility in the car. For a sideloaded GitHub APK, follow [Android Auto setup](../../android/README.md#android-auto-with-a-github-apk). |

For source builds and target-specific checks, use [iOS development](../../ios/DEVELOPMENT.md) or [Android development](../../android/DEVELOPMENT.md).
