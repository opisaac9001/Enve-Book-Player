# iOS releases

Open changes against `develop` and use the [release guide](../docs/publishing/public-source-release.md) to promote a tested build. Version tags identify the source for individual releases.

- Build and run the [AllTests plan](DEVELOPMENT.md) on an Apple-silicon simulator. Exercise upgrades with existing profiles, library data, downloads and reading positions.
- Use the shared `enve` scheme in `ios/enve.xcodeproj`. Verify recursive submodules before resolving packages.
- Check the App Store version and build number, signing, app groups, CloudKit, companion targets, privacy declarations and embedded framework metadata before uploading.
- Record the source commit and distribution build together. Verify a TestFlight update before releasing to the App Store.
