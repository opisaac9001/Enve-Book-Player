# Production release checklist

A production release is ready only when every gate is complete against the same source revision and signed app bundle.

## Repository gate

- [ ] Read `enve.phoneReleaseNumber` and `enve.wearReleaseNumber` from [gradle.properties](../../gradle.properties). The phone uses its release number directly. Wear adds 1,000,000 to its own. Confirm the final codes are unused across all tracks and form factors in Play Console and higher than the builds they replace. Check the standalone APK upgrade path separately.
- [ ] Target SDK is 36 and native libraries satisfy 16 KB page alignment.
- [ ] Privacy and website links use `https://envemedia.com`.
- [ ] In-app acknowledgements include the resolved release inventory and bundled legal documents.
- [ ] Downloadable Qwen and Whisper models are revision-pinned and SHA-256 verified.
- [ ] libmobi, whisper.cpp, jcifs-ng, model, and provider-logo provenance are recorded.
- [ ] LGPL replacement and installation instructions are published.
- [ ] Release lint passes for the phone and Wear apps.
- [ ] Complete the local gate. The final clean-checkout rerun remains part of signed-candidate production evidence:

  ```sh
  ./scripts/verify-provenance
  ./gradlew --no-daemon test :app:verifyAcknowledgementsInventory :app:generateReleaseDependencyInventory :app:lintRelease :wear:lintRelease :app:assembleDebug :wear:assembleDebug :app:assembleRelease :wear:assembleRelease :wear:bundleRelease
  ./gradlew --no-daemon :app:bundleRelease
  ```

- [ ] Complete the connected-device suite on a device whose WebView is healthy:

  ```sh
  ./gradlew --no-daemon :app:connectedDebugAndroidTest
  ```

  Record the device, OS, build number and test results for this candidate. Recheck on the Pixel 7a and confirm the existing library survives the upgrade.

## Signed candidate and evidence

- [ ] Sign the phone and Wear bundles with the Play upload key from the reviewed source revision.
- [ ] Run the production evidence builder with the matching public commit and signed bundles:

  ```sh
  ENVE_PUBLIC_SOURCE_REVISION="$(git rev-parse HEAD)" \
  ENVE_APP_BUNDLE=<signed-app.aab> \
  ENVE_WEAR_BUNDLE=<signed-wear.aab> \
  ENVE_ZIPALIGN=<android-sdk>/build-tools/35.0.0/zipalign \
  ENVE_LLVM_READOBJ=<android-ndk>/toolchains/llvm/prebuilt/<host>/bin/llvm-readobj \
  ./scripts/build-release-evidence production
  ```

- [ ] Confirm both signatures verify, the sensitive/build-path scan is empty, and `SHA256SUMS` matches.
- [ ] Retain the evidence bundle, mapping files, native symbols, and corresponding source archives with the release tag.

## Public source gate

- [ ] Check out the reviewed commit on `main` with recursive submodules.
- [ ] Confirm Android Auto source, manifest entries, resources, and tests are present in the checkout.
- [ ] Review the full public diff and confirm no credentials, signing material, local configuration, diagnostics, or user data are present.
- [ ] Build, lint, and test a fresh clone independently.
- [ ] Record the source commit and signed artifact digest in release evidence.

## Manual and hardware gate

- [ ] Complete `docs/testing/manual-test-plan.md` on the Pixel 7a with clean runtime logs.
- [ ] Test Android Auto on a compatible vehicle or Desktop Head Unit.
- [ ] Test the Wear companion on a physical Wear OS device.
- [ ] Test remote and downloaded playback on physical Cast hardware.
- [ ] Verify Health Connect permission grant, denial, revocation, 30-day sleep access, and data deletion behavior.
- [ ] Verify each promoted server integration with a real account; include Komga reading direction with an affected library.
- [ ] Exercise Qwen, Whisper, and Gemini Nano setup on supported hardware, including cancellation, corrupt-download rejection, and model removal.
- [ ] Exercise sync reliability on a real linked pair: highlight location repair, KOReader hash repair against a live KOSync server, and the rewind confirmation path.
- [ ] Exercise the StoryAlign quality chips, `Run again` and `Restore Previous`, against a real alignment job.

## Website and Play Console gate

- [ ] Publish the updated privacy pages and verify `https://envemedia.com/privacy-policy` from a phone and desktop browser.
- [ ] Complete the Google Play Data safety form using the actual SDK and network behavior documented by the privacy policy.
- [ ] Complete the Health apps declaration and justify `READ_SLEEP`; include the required privacy-policy link and screenshots or video.
- [ ] Verify app access instructions, ads declaration, content rating, target audience, store category, contact details, and support URL.
- [ ] Upload current phone, tablet, Android Auto, and Wear screenshots that contain no private library or account data.
- [ ] Configure the tip-jar product described in `play-tip-jar.md` and test it through Play licensing.
- [ ] Upload the signed candidate to internal testing and review automated device, accessibility, stability, and pre-launch reports.

## Rollout gate

- [ ] Resolve every blocker from internal testing and regenerate evidence if the binary changes.
- [ ] Promote the unchanged artifact through closed or open testing as required by the account.
- [ ] Start a staged production rollout and monitor Android vitals, crashes, ANRs, reviews, playback failures, and sign-in failures.
- [ ] Pause the rollout if a release-blocking regression appears; expand only after the observation window is clean.
- [ ] Tag the exact commit used to build the released artifact.

## Historical device results

Green on the HiBreak at build 52: 71 tests, no failures.
An earlier run on the same device, before rebooting, reported two failures that were not
build 52 regressions: `EbookSearchServiceTest.navigatesRepeatedQuotesWithoutChangingTheDocument`
timed out after 10 s because the device's sandboxed WebView services were marked
`process is bad`, failing identically on the pre-wave revision, and
`AndroidAutoMediaLibraryTest.playbackSpeedButtonCyclesAndPersists` failed in the full-suite run
while passing in isolation. Both pass after a reboot.
