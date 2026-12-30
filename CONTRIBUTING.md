# Contributing to Enve Book Player

Focused fixes, provider improvements, accessibility work, documentation, and well-scoped features are welcome.

Questions and early ideas belong in [GitHub Discussions](https://github.com/opisaac9001/Enve-Book-Player/discussions). Use Issues for reproducible bugs and work that is ready to be tracked. Report vulnerabilities privately through [GitHub's security advisory form](https://github.com/opisaac9001/Enve-Book-Player/security/advisories/new), never in an issue or discussion.

## Before writing code

1. Search the existing discussions, issues, and pull requests.
2. Start a discussion before committing to a large feature, architecture change, new dependency, or new backend. Once the scope is concrete, open an issue so the work can be tracked.
3. Keep each contribution focused on one problem.
4. Build the unmodified app first so existing failures are not mistaken for regressions.

## Fork and open a pull request

The quickest command-line workflow is:

```sh
gh repo fork opisaac9001/Enve-Book-Player --clone
cd Enve-Book-Player
git fetch upstream develop
git switch -c fix/short-description upstream/develop
git submodule update --init --recursive

# Make and verify your changes, then:
git push -u origin fix/short-description
gh pr create --repo opisaac9001/Enve-Book-Player --base develop
```

You can also use GitHub's **Fork** button, clone your fork, create a focused branch, and open a pull request against this repository’s [`develop` branch](https://github.com/opisaac9001/Enve-Book-Player/tree/develop). Use the [release guide](docs/publishing/public-source-release.md) to distinguish development builds, nightlies and stable releases. Maintainers may convert an Issue into a Discussion when the topic needs exploration before it becomes tracked work.

## Pull request checks

PRs into `develop` run the public source scan, both platform source scans, workflow lint and CI selection tests. By default, GitHub waits until merge to build the apps and run their tests. The required **Build and test** and **Compile Android** checks confirm the selected jobs finished as expected. A green PR without a test label can still contain an app build or test failure.

Add labels to run app checks before merging. Combining labels adds coverage. Removing a label recalculates the selection.

| Label | Checks before merge |
| --- | --- |
| `test:full` | Both full platform checks |
| `test:ios` | Full iOS simulator plan |
| `test:android` | Android debug and minified release builds and all modules’ unit tests |
| `test:servers` | Server and sync suites on iOS, Android debug build and unit tests |
| `test:reader` | Reader, narration and sync suites on iOS, Android debug build and unit tests |
| `test:playback` | Playback, narration and sync suites on iOS, Android debug build and unit tests |

The iOS job builds once. Selected areas share a simulator launch except for two speech suites that need separate audio sessions. The runner compares the result identifiers with Xcode’s compiled test plan. Run `python3 -B -m unittest discover -s scripts/ci` to check selection changes locally.

### Reusing local test results on develop

The repository owner can run `./scripts/ci/test-and-record` from a clean, reviewed checkout of a pushed PR commit on a Mac with GitHub CLI and both [iOS](ios/DEVELOPMENT.md) and [Android](android/DEVELOPMENT.md) toolchains. Only run reviewed code on a trusted Mac. Set `DERIVED_DATA_PATH` to reuse an existing Xcode build directory. The command runs the full iPhone Air simulator plan, Android unit tests and debug and release builds. After success it posts a commit status with the tested Git tree ID. No logs or artifacts are uploaded.

On a push to `develop`, GitHub still builds both apps. It skips repeating the tests only when the merged PR head has a successful **Local app tests** status from the owner for the exact merged tree. A missing result, changed tree or failed lookup runs the full suites. The [nightly workflow](.github/workflows/nightly.yml) requires all three workflows to pass on the exact `develop` commit.

PRs into `main`, pushes to `main` and manual platform runs always use full checks.

## Project conventions

- Follow the platform guide for the code you are changing: Swift 6 and MainActor-default isolation for Apple-platform code, or idiomatic Kotlin and structured concurrency for Android.
- Prefer clear names and small focused types. Comment reasoning, compatibility constraints, protocol details, and non-obvious workarounds when the code alone cannot explain them.
- Do not add section banners or comments that narrate obvious code.
- Do not add placeholder code or speculative abstractions.
- Follow the existing feature, provider, persistence, and service boundaries.
- Match the app's established visual language and accessibility behavior.
- Never weaken network, credential-storage, signing, or entitlement behavior without discussing it first.

## Privacy and secrets

Never commit or paste into an issue:

- passwords, API keys, authorization headers, or refresh tokens
- private server addresses or signed media URLs
- downloaded books, personal covers, or library databases
- diagnostic exports containing user or server data
- populated developer settings or signing files

Use invented values in tests and reports. Remove the entire secret rather than leaving a recognizable prefix.

## Verifying a change

Install [Gitleaks](https://github.com/gitleaks/gitleaks) and review the hooks in `.githooks/`. Check `git config --get core.hooksPath` before enabling them. If no hooks are configured, run `git config --local core.hooksPath .githooks`. Keep existing custom hooks and have them run `scripts/check-public` for staged changes and outgoing commits.

Before opening a pull request:

1. Review the complete diff for unrelated changes, temporary files, and private data.
2. Build the affected platform: the `enve` scheme on an Apple-silicon iOS Simulator, or the Android Gradle targets documented in `android/DEVELOPMENT.md`.
3. Run the affected platform's unit and regression tests.
4. Confirm there are no new errors or warnings.
5. Install and launch the app for runtime changes.
6. Exercise every affected user-facing path with representative data.
7. Build any other target affected by the change.
8. Update documentation when setup, behavior, architecture, or security assumptions change.

## Pull requests

Include:

- the problem and user-visible outcome
- the important implementation choice, when one exists
- exact build and runtime checks performed
- screenshots or a short recording for visible UI changes
- known limitations or follow-up work

## Contribution licensing

Contributions are accepted on an inbound-equals-outbound basis. By intentionally submitting a contribution, you license it under the GNU Affero General Public License v3.0 only (`AGPL-3.0-only`) in [LICENSE.md](LICENSE.md). You retain ownership of your contribution. No separate contributor agreement grants Enve broader relicensing rights unless you separately agree to one in writing.
