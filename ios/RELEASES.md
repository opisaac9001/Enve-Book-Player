# iOS releases

Open changes against `develop` and use the [release guide](../docs/publishing/public-source-release.md) to promote a tested build. Version tags identify the source for individual releases.

## Verify the candidate

- Build and run the [AllTests plan](DEVELOPMENT.md) on an Apple-silicon simulator. Exercise upgrades with existing profiles, library data, downloads and reading positions.
- Use the shared `enve` scheme in `ios/enve.xcodeproj`. Verify recursive submodules before resolving packages.
- Check the App Store version and build number, signing, app groups, CloudKit, companion targets, privacy declarations and embedded framework metadata before uploading.
- Record the source commit and distribution build together. Verify a TestFlight update before releasing to the App Store.

## TestFlight and Xcode Cloud

The [nightly workflow](../.github/workflows/nightly.yml) updates a Git branch. Distribution requires a separate [Xcode Cloud workflow](https://developer.apple.com/documentation/xcode/distributing-your-xcode-cloud-builds-through-testflight) connected to the app in App Store Connect.

1. Select the combined repository, `ios/enve.xcodeproj` and the shared `enve` scheme. Verify [submodule setup](ci_scripts/ci_post_clone.sh) on a clean cloud build.
2. For cloud storage sign-in, provision the ignored `enve/Configuration/DeveloperSettings.plist` from private build settings before compilation. Use the [development setup](DEVELOPMENT.md) and the example plist. The post-clone script does not supply OAuth client IDs.
3. For betas, use a [branch change](https://developer.apple.com/documentation/xcode/configuring-start-conditions) on `nightly` only. Archive for iOS and add the TestFlight post-action for the approved group. Avoid a second timer or a trigger on every feature PR.
4. Match the source SHA and build number to the processed build in TestFlight. Check that it appears for the intended testers and installs over the previous build.
5. For a release candidate, archive the reviewed `main` commit for App Store distribution. Verify that build in TestFlight before selecting the same build for App Review. [Internal-only builds](https://developer.apple.com/help/app-store-connect/test-a-beta-version/add-internal-testers) cannot go to external testers or the App Store.
