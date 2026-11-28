# Silo catalog compatibility

Silo libraries use paged server queries. The cached recent-book preview is not the complete library. Author, narrator, series, genre, language, and supported reading-status filters run before pagination. Expired cursors restart only the affected library; failed refreshes retain previously loaded books and show a retry action.

Series queries and directories resolve the selected library's declared media type from `/user/libraries`. Requests retain that library ID and existing exclusions. Unknown or missing metadata produces an error instead of an unrestricted query. Narrators apply to audiobooks; combining a narrator with ebook scope returns no matches.

## Verified servers

The same synthetic catalog was tested against official Silo builds 2249 and 3023: 120 audiobooks and 120 ebooks, with author, narrator, series, genre, language, and progress records. Login, discovery, complete pagination, selected-library isolation, reading/listening status, directory search beyond the preview, combined filters, and invalid-cursor recovery passed. iPhone Air UI checks covered the all-media ebook-series directory and paging to title 119.

Records were seeded directly. These checks cover catalog integration, not filesystem scanning, media playback, TLS, OAuth, or every past or future server API.

## Reproduction

Run `scripts/silo-catalog-fixture.py --port 57881` for the local synthetic fixture. Pass `TEST_RUNNER_ENVE_SILO_CATALOG_FIXTURE_URL=http://127.0.0.1:57881` to `xcodebuild` when running `SiloCatalogLoadingUITests` with the `UISmokeTests` plan on a dedicated simulator.

`SiloBuild2249LiveTests` and `SiloBuild2249UITests` are opt-in tests for a disposable seeded server. Set `ENVE_SILO_2249_CONFIG` (or the `TEST_RUNNER_`-prefixed form for `xcodebuild`) to a private JSON file containing `url`, `username`, and `password`. The same interface can target either verified server build. Never commit the configuration or use a personal library as a fixture.
