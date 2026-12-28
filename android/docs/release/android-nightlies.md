# Android nightlies

Download the newest `Enve-Nightly-*.apk` from [GitHub prereleases](https://github.com/opisaac9001/Enve-Book-Player/releases?q=android-nightly). Enve Nightly uses a separate package (`com.enve.app.nightly`) and signing key. It starts with an empty library and can run alongside stable. Install a newer nightly over the previous one to keep nightly data.

The [Android nightly workflow](../../../.github/workflows/android-nightly.yml) checks `main` daily at 08:43 UTC. It waits for a commit with passing Android CI and public source checks, and skips commits already tagged. Maintainers can also run it manually from `main`. The workflow leaves the stable download, Google Play and the iOS `nightly` branch alone.

## Verify a download

Download the APK and its `.sha256` file into the same directory. Use Android SDK Build Tools to compare the signing certificate SHA-256 digest with a trusted previous nightly. Each release also includes the fingerprint in `build-evidence.txt` and a `SHA256SUMS` file covering all other assets.

```sh
sha256sum --check Enve-Nightly-*.apk.sha256
apksigner verify --print-certs Enve-Nightly-*.apk
```

## Build from source

Unpack `Enve-Android-source.tar.gz`, which includes the pinned Foliate source. Follow the [Android setup instructions](../../DEVELOPMENT.md). Set the build number to the one in `build-evidence.txt` and leave release signing variables unset.

```sh
cd source/android
./gradlew -Penve.nightlyCode="$BUILD_NUMBER" :app:assembleRelease
```

The result is an unsigned APK. See [LGPL replacement](lgpl-replacement.md) for dependency source and rebuilding instructions.

## Signing configuration

Restrict the `android-nightly` GitHub environment to the `main` branch. Store the base64-encoded nightly keystore (alias `nightly`) and its password as environment secrets `NIGHTLY_KEYSTORE` and `NIGHTLY_PASSWORD`. Set the environment variable `NIGHTLY_CERT_SHA256` to the lowercase certificate digest without separators. Keep a recovery copy outside the repository.

Only the signing job uses this environment. It runs on a fresh runner without a checkout. The build job runs Gradle without signing credentials. Only the publishing job can write releases. Keep the workflow's run number increasing across updates because Android uses it as the version code.
