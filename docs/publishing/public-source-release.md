# Branches and releases

## Everyday changes

GitHub opens on `main`, the stable branch. Start work from the latest `develop` and open a focused pull request back to it. Both apps live here, so a change that crosses platforms can ship in one review. Use the [contribution guide](../../CONTRIBUTING.md) for setup. Squash routine feature and fix branches after the checks pass.

Keep real server accounts, developer settings, signing material, diagnostics and internal notes outside Git. Public tests use synthetic data. Pull request workflows have read-only repository access. Never run contributor code in a job that holds production credentials.

## Nightly

At 08:23 UTC, the [nightly workflow](../../.github/workflows/nightly.yml) checks the latest push to `develop`. It advances `nightly` only when that exact commit passed the iOS, Android and public source workflows. It leaves the previous build in place when checks fail or are incomplete. A maintainer can rerun the workflow from `main`. Never push to `nightly` manually.

For iOS, check out `nightly` with its submodules and use the [simulator instructions](../../ios/DEVELOPMENT.md). The [iOS release checklist](../../ios/RELEASES.md) describes how to connect `nightly` to TestFlight in Xcode Cloud. GitHub updates the branch only. It does not sign builds or upload them to either store.

## Android builds on main

[Android CI](https://github.com/opisaac9001/Enve-Book-Player/actions/workflows/android.yml?query=branch%3Amain) builds and tests the standard app on every push to `main`. Pull requests and `develop` also run validation. GitHub does not sign or publish APKs automatically.

For a public APK, build the exact reviewed `main` commit locally and sign it with the existing GitHub release key. Check the signing certificate against the previous GitHub APK before publishing. Follow the [Android release checklist](../../android/docs/release/production-checklist.md).

## Stable release

1. Review the changes since the previous platform tag, including migrations, notices, submodule pins and version numbers. Resolve any release blockers in `develop`.
2. Open a pull request from `develop` to `main`. For a stabilization period, cut a temporary `release/<version>` branch at the reviewed commit. Bring any stabilization fixes back to `develop` too.
3. Wait for all required checks, review the diff, and test upgrades on the affected platforms. Merge the release only after maintainer approval. Keep `develop` and `nightly` protected from deletion.
4. Build from a clean recursive checkout of the merged `main` commit. Match the commit, version and build number to the signed artifact. Keep the existing app identifiers, entitlements, signing identities and update channels.
5. Tag the tested commit, never the tip of a branch that has moved since testing. Keep the existing Android convention, for example `v1.2.73`. Use a distinct iOS tag such as `ios-v1.2.91-build-123`. Never move an existing release tag.
6. Publish release notes, checksums, matching source including pinned dependencies, and required license and relinking material. Keep signing files, raw build logs and debug symbols in restricted storage. Verify the download and update path.

For urgent fixes, branch from `main`, review the fix there and bring it back to `develop` immediately. After each release, sync `main` back into `develop` through a merge pull request to preserve ancestry. Never force-reset a shared branch.

If a secret is exposed, revoke or rotate it immediately. Follow [GitHub’s removal process](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/removing-sensitive-data-from-a-repository) and check workflow logs, artifacts, tags and forks.
