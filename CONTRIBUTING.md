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

Every pull request runs the public source scan. For a PR into `develop`, GitHub compares the proposed merge with its base and lists the chosen checks in the Actions job summary. Changes to shared tooling and workflows run both full builds. Common documentation and screenshot changes skip both builds.

| Change | Checks |
| --- | --- |
| iOS providers or sync | Build once, then run server, sync and related suites |
| iOS reader, playback or narration | Build once, then run the affected simulator groups |
| Other iOS changes, including models, persistence or build settings | Full iOS plan |
| Android app UI Kotlin or test Kotlin only | Debug APK and unit tests across all modules |
| Other Android code or build changes | Debug APK, unit tests across all modules and minified release APK |

A cross-platform PR combines both selections. Renames check both paths. Unrecognized areas use the full platform plan, and unrecognized top-level paths run both platforms. The [selection rules](scripts/ci/plan.py) and [iOS suite groups](scripts/ci/ios_tests.py) live in the repository.

Maintainers can add labels to expand a PR's coverage. Adding or removing a label recalculates the selection. Labels never remove checks required by the files.

| Label | Additional coverage |
| --- | --- |
| `test:full` | Both full platform checks |
| `test:ios` | Full iOS simulator plan |
| `test:android` | Full Android checks including the minified release build |
| `test:servers` | Server and sync suites on iOS, Android debug build and unit tests |
| `test:reader` | Reader, narration and sync suites on iOS, Android debug build and unit tests |
| `test:playback` | Playback, narration and sync suites on iOS, Android debug build and unit tests |

The iOS job compiles once and selects suites from Xcode’s compiled test plan. Selected areas share a simulator launch, with separate launches for two speech suites that need independent audio sessions. Xcode can retry failures once. The job checks each result bundle against the selected test identifiers and reports the number selected by area and the final results for each launch.

PRs into `main`, manual platform workflow runs and pushes to `develop` and `main` use full checks. The [nightly workflow](.github/workflows/nightly.yml) still requires all three workflows to pass on the exact `develop` commit. Run `python3 -B -m unittest discover -s scripts/ci` to check selection changes locally.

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
