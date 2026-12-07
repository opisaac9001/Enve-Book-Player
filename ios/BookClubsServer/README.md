# book club: by Enve

A self-hosted reading club with a browser client and a documented HTTP API. A single instance serves members on their own devices. It stores accounts, membership, reading plans, manual check-ins and opted-in progress, chapter discussions, notes, nominations, votes, and any book copies the host chooses to share. Members can also bring their own copy. Members never give the instance their own library-server credentials; shared catalogs belong to the operator.

See the [product roadmap](ROADMAP.md) for comparisons and planned features.

## Run it in a homelab

You need Docker with Compose 2.24 or newer, or Node 24 or newer. Nothing else: the service has no runtime npm dependencies and keeps everything in one SQLite file plus a folder of hosted copies.

### Install with Docker Compose

From `BookClubsServer`:

```sh
cp config/compose.env.example .env          # optional; every value has a safe default
docker compose up --build -d
docker compose exec book-club node src/homelab/setup.mjs --name "Your name" --username you
```

Setup creates the first administrator. It prompts twice for the password without echo and prints a recovery key once; store both privately. Open [http://localhost:8794](http://localhost:8794) and sign in. Nothing on the network can become an administrator, so until setup runs nobody can create invitations. Setup refuses to run once an administrator exists.

Without a terminal, pipe the password: `printf '%s\n' "$PASSWORD" | docker compose exec -T book-club node src/homelab/setup.mjs --name "Your name" --username you --secrets-stdin`. To promote an existing recovery-key profile instead, add `--existing` and supply its recovery key on the first line (or at the hidden prompt) followed by the new password; the profile keeps its clubs, gains a username, and its earlier sessions are signed out.

The database and hosted copies live in the Compose `data` volume. Passwords are stored as scrypt hashes (N = 2^17, r = 8, p = 1); recovery keys and session tokens as SHA-256 hashes. The operator can still read everything else the service stores, including private notes and journals, so treat the volume and its backups as private.

### Install with Node

```sh
npm run setup -- --name "Your name" --username you
npm start                                    # listens on 127.0.0.1:8794, database ./data/book-club.sqlite
```

`BOOK_CLUB_DATABASE` chooses the SQLite file (pass the same path to setup with `--database`), `BOOK_CLUB_HOST` the listen address and `BOOK_CLUB_PORT` the port. Hosted copies go beside the database in a folder ending in `.hosted-books` unless `BOOK_CLUB_MEDIA_DIRECTORY` says otherwise. Migrations run on startup. `npm install` is only needed for the Worker tooling.

### Reach it from other devices

A new install answers on loopback only, and browser sign-in works only from a loopback address until a public origin is configured, so a session cookie never crosses the network by accident. Native and API clients use bearer tokens and are not limited this way, but they still send passwords, so use HTTPS for them too.

1. Put an HTTPS reverse proxy in front of the service; [config/Caddyfile.example](config/Caddyfile.example) is a complete Caddy configuration for a proxy on the same host.
2. Set `BOOK_CLUB_PUBLIC_ORIGIN` to the exact origin members open, such as `https://club.example.net`. Over HTTPS the cookie becomes `__Host-` and `Secure` and the service sends `Strict-Transport-Security`. An `http://` origin is accepted for a trusted LAN, but then passwords and cookies travel unencrypted.
3. Set `BOOK_CLUB_TRUSTED_PROXIES` to the address the proxy connects from, as the service sees it, so sign-in throttling uses each visitor's own address. With Compose and a proxy on a Linux host this is usually the Compose network gateway (`docker network inspect bookclubsserver_default -f '{{range .IPAM.Config}}{{.Gateway}}{{end}}'`), not `127.0.0.1`.
4. Restart with `docker compose up -d` and check **Admin → Diagnostics**; it warns about a missing origin, plain HTTP and a missing trusted proxy.

The browser builds invitation links from the address in its own location bar, so create invitations from the public address.

### First club, step by step

**Administrator.** Sign in and open **Admin**. The setup guide walks through the registration policy (invitation-only by default), a sign-up invitation, choosing a host, an optional library and the first club. Diagnostics shows schema, storage, origin and security checks without secrets, catalog addresses or file paths. Libraries are configured on the host, never in the browser; see [Catalog plugins](#catalog-plugins).

**Host.** New profiles are members. After an administrator makes you a host, open **Start or join a club**. The guided setup covers the club name, an optional first book, checkpoints and dates, then invitations. A checklist on the club page shows any remaining setup. To bring someone new straight into the club, give that club code to an administrator, who creates a sign-up invitation for it; the resulting link signs the person up and joins them in one step.

**Member.** Open the invitation link, choose a username and password, and keep the recovery key shown once. In the club: check in at checkpoints, optionally share a progress percentage, discuss, nominate and vote. Notes and the journal stay private to their author.

### Read together

- **Reading map:** see checkpoint check-ins and percentages members explicitly share. It excludes blocked readers and never shows private reader positions or activity times.
- **Passage conversations:** select text in a hosted EPUB, write a note, review its audience and confirm posting. Spoiler protection uses checkpoints. The Foliate reader supports replies, reactions and jumps to visible passages without moving the saved reading place until the reader turns the page. Anchors and their quotes stay tied to that exact hosted copy; replacement copies do not reuse them. PDF and audio use checkpoint discussions.
- **Quiet rooms:** join a scheduled session explicitly, read with a host-controlled timer, then move into discussion. Visiting alone does not publish presence.
- **Next book:** nominate with a reason, vote, and let the host arrange the reading queue. Dates are plans; starting a book always requires a host action.
- **Scrapbooks:** finished reads collect featured moments, quotes, predictions, reviews and a timeline while keeping spoiler and block rules.

These features are available in the browser and the documented API. Native clients can adopt the advertised capability flags independently.

### Bring your own book

No catalog is needed. A host creates the read by title and author, members use whatever copy they own, in any app or on paper, and check in at checkpoints. Members can label their own edition's chapters, pages or audio timestamps per checkpoint for themselves, and sharing a progress percentage is always opt-in. Catalogs and hosted copies, below, are optional extras for operators who have books they are allowed to share.

### Roles

Every profile has one of three roles, and only an administrator changes them:

| | Member | Host | Administrator |
| --- | --- | --- | --- |
| Join clubs by invitation, download shared copies, check in, share progress by choice, nominate, vote, post, reply, react, report, edit or delete own posts | yes | yes | after joining a club as a member |
| Start a club; manage its reading plan, checkpoints, prompts, polls, club invitations and members; remove any post; review reports; hand the club to another host | no | own clubs | every club, without joining |
| Browse a library catalog | no | libraries an administrator granted | all |
| Import a shared copy for a reading | no | own clubs, with the sharing permission and a library grant | every club |
| Registration policy, sign-up invitations, roles, sharing permission, library grants, disabling accounts, reassigning a club's host | no | no | yes |

New profiles are members. Hosts cannot promote themselves, cannot act on another host's club, and cannot leave or be removed from a club they host until they hand it over to an active member who is a host or administrator. Administrators cannot disable themselves or drop their own role, the last enabled administrator cannot be removed, and a host or administrator who still owns clubs cannot be made a member until the clubs are reassigned. When a profile is deleted its clubs pass to the earliest member who may host, else to an administrator. A disabled account loses every session at once and can no longer manage clubs, even for a copy import that was already running. Profiles that owned a club before roles existed became hosts with the sharing permission during the upgrade; nothing else changes for existing data, and the original 0001 to 0005 databases still upgrade in one step.

### Accounts, invitations and administration

New installs are invitation-only. An administrator opens **Admin** in the browser to create sign-up invitations (1 to 30 days, 1 to 100 uses), share the `#invite=` link or code, revoke invitations, switch registration between invitation-only, open and closed, assign roles, grant the sharing permission and per-library access, disable or re-enable accounts, see every club, and reassign a club whose host is gone. A sign-up invitation admits a new profile to the instance; a club invitation, created by the club's host, lets an existing profile join that club. Hosts never control instance sign-up.

To bring someone straight into one club, the club's host creates a club invitation and gives its code to an administrator, who creates a sign-up invitation for that club code in **Admin**. The resulting link carries both codes (`#invite=…&join=…`). A new member signs up and joins that club in one step; the registration policy still applies, the invitation only works together with a current code for its club, and a failed join creates no profile and spends no invitation. Someone who already has a profile signs in and joins with the club code as usual. A club code on its own never creates a profile on an invitation-only instance.

`BOOK_CLUB_REGISTRATION` seeds the policy for a database that has never had it set; an administrator's later choice in the browser wins.

Members sign in with a username and password or restore with their recovery key. On a password profile, restoring with the recovery key signs out every other device and issues a new key, and the member can then set a new password without the old one for five minutes. **Settings** offers password change, a new recovery key, signing out other devices, and profile deletion; on password profiles the password change, new recovery key and deletion confirm with the current password, while signing out other devices needs only the current session. Enve supports password sign-in and recovery keys. Older recovery-key-only profiles can add a password from the browser by restoring with the recovery key.

### Profiles, follows, books and shelves

Everything social stays inside one instance and is opt-in. A profile is a preset avatar, a short bio and a few genres; members choose whether they appear in people search and whether follows need their approval (the default). Follows never open a club: club posts stay with the club's members, followers-only posts stay with accepted followers, and blocking someone ends the relationship in both directions and hides each from the other everywhere, including notifications.

Members keep personal shelves (want, reading, finished, stopped) that are private unless an entry is shared with followers or the instance; administrators see shelves exactly like anyone else. Book pages are built from metadata members enter themselves, with no outside lookups: a known ISBN matches first, otherwise title and author must match and must not carry conflicting ISBNs. The host who added a book or an administrator can tidy its details and link editions onto one page. Hosts can link a club read to a book so the page shows that club's reading to its members only. Reviews, recommendations, questions and updates make up a chronological social feed with per-post audiences, comments, reactions, server-side spoiler concealment and club- or instance-scoped moderation. Shelf changes never post on your behalf; sharing is always a separate, explicit post.

In-app notifications cover replies, mentions, follow requests and acceptances, new polls and new club reads. They carry pointers rather than text, disappear the moment the member could no longer see what they point at, and can be tuned per category and muted per club. The instance sends no email or push messages.

### Club home, moments, scrapbooks and sessions

Each club has a home page the host can describe and theme with a preset banner, listing upcoming sessions and the shelf of books already read. During a read, members share short reading moments, quotes and predictions anchored to checkpoints. Spoilers stay hidden until a member has checked in or chooses to reveal them, and predictions stay sealed until their reveal checkpoint or the end of the read, with no shortcut for hosts or administrators. Members can filter moments to where they are in the book, and can label their own edition's chapters, pages or audio timestamps per checkpoint for their own use only.

When a read closes, its scrapbook gathers the poll that chose it, the moments the host featured, the most-reacted favorites, the predictions, a timeline, the linked book and the members' reviews of it, all assembled live so anything hidden or removed stays out. Hosts schedule reading sessions with RSVPs, a server-clock countdown, an explicit join-presence heartbeat that expires on its own, and calendar downloads. Scheduling or changing a session notifies members through the same muteable notification layer.

### Meeting times, reading plans and reminders

Hosts can ask members when they are free before scheduling: a meeting poll offers up to 12 proposed times with a time-zone label, members answer yes, maybe or no for each, and the host picks a time to create a reading session with the usual RSVPs and calendar download. Book polls stay separate. Hosts can save reading plans as reusable templates, either for themselves across their clubs or for one club, apply a template to the current read with a start date and an interval, and re-date an existing plan. Dates keep the same local time across daylight-saving changes. Members can turn on in-app reminders before sessions and before checkpoint due dates in **Settings**; they are off by default, respect per-club mutes and never send email or push messages.

### Journal and year in review

Each member has a private journal: dated entries with optional text, a quote and where it appears, a favorite mark, and a link to a book or a club read. The website and API expose it only to its author, including when the requester is an administrator. The server operator can still read the underlying database and backups. A link to a club read is hidden once the author leaves that club. Members can set a yearly reading goal, see a year in review built from their finished shelf and journal, and download the whole journal as JSON. Nothing in the journal is shared unless the member writes a separate post.

### Back up, restore and upgrade

`npm run backup -- --output <new folder>` writes a backup while the service keeps running: SQLite's online backup takes a consistent snapshot, and the hosted copies that snapshot refers to are copied beside it with a SHA-256 for every file. The folder appears only when complete. In Compose:

```sh
docker compose exec book-club node src/homelab/maintenance.mjs backup --output /data/backups/2026-11-30
mkdir -p ~/book-club-backups && docker compose cp book-club:/data/backups/2026-11-30 ~/book-club-backups/
```

Copy backups off the host and outside this source tree. The local `backups/` folder is also ignored by Git. A backup holds everything the service stores, including private journals and notes, reading positions, session and recovery-key hashes, and hosted book files. Keep it private. It never contains catalog configuration or credentials, `.env` files or other configuration; keep those separately.

Restore only into a fresh location with the service stopped. The tool verifies the format, every file's size and hash, the layout and the database integrity, refuses links and unexpected files, and never replaces an existing database or a non-empty hosted-copy folder:

```sh
docker compose stop book-club
docker compose run --rm book-club sh -c 'mkdir -p /data/previous && mv /data/book-club.sqlite* /data/previous/ && node src/homelab/maintenance.mjs restore --from /data/backups/2026-11-30'
docker compose start book-club
```

For a direct install use `npm run restore -- --from <backup> --database <new path>` and pass `--media-directory` when hosted copies live elsewhere. A backup from an older version restores and is upgraded when the service starts; a backup from a newer version is refused.

To upgrade a Compose install:

1. Fetch the new version and run `docker compose build`.
2. Run `docker compose run --rm book-club node src/homelab/maintenance.mjs check` (for Node, `npm run check`). It opens the database read-only with the new build, lists the migrations it will apply, runs a quick integrity check, and fails if the database is newer than the build.
3. Back up with the running service as above.
4. Run `docker compose up -d`. Migrations run on startup; **Admin → Diagnostics** should report the schema as up to date.

Migrations only move forward, and an older build does not undo them; its `check` reports such a database as newer than the build. To roll back, build the previous version and restore the pre-upgrade backup into a fresh location.

### Catalog plugins

Catalogs are optional. To add one with Compose:

1. Copy `config/catalogs.example.json` to `config/catalogs.json` and `config/catalog.env.example` to `config/catalog.env`; both copies are ignored by Git. Keep only the entries you want.
2. Replace each example address with one the container can reach: a LAN address, or a service name only if you attach Book Club to that provider's Docker network.
3. **Grimmory:** enable OPDS in Grimmory, create an OPDS user that can see only the libraries you intend to share, and put its name and password in `GRIMMORY_OPDS_USER` and `GRIMMORY_OPDS_PASSWORD`. Use Grimmory's base URL; the plugin adds the OPDS path.
4. **Audiobookshelf:** create an API key under **Settings → API Keys** for a user who can see only the shared library (and may download, if hosts will share copies), put it in `ABS_CATALOG_TOKEN`, and set `libraryId` to the id in that library's Audiobookshelf address.
5. Set `BOOK_CLUB_CATALOG_CONFIG=/config/catalogs.json` in `.env`, run `docker compose up -d`, and grant the library to a host in **Admin**. An invalid file or an empty credential variable stops the service at startup; `docker compose logs book-club` shows why.

For Node, point `BOOK_CLUB_CATALOG_CONFIG` at the local file and export the credential variables in the service's environment.

| Plugin | Configuration | Capabilities |
| --- | --- | --- |
| OPDS | `type: "opds"`, URL of an OPDS 1 Atom or OPDS 2 JSON catalog | Navigate feeds, page through titles, and search when the catalog advertises search. Without a search endpoint, search filters the current feed page. [OPDS specifications](https://specs.opds.io/) |
| Grimmory | `type: "grimmory"`, Grimmory base URL, `usernameEnv` and `passwordEnv` for a Grimmory OPDS user | Browse and search Grimmory's OPDS catalog. Enable OPDS in Grimmory and restrict the OPDS user's library permissions. [Grimmory OPDS setup](https://grimmory.org/docs/integration/opds/) |
| Audiobookshelf | `type: "audiobookshelf"`, Audiobookshelf base URL, `libraryId` for a books library, and `tokenEnv` for an API key | Browse and search the configured library using the permissions of that key. [Audiobookshelf API keys](https://audiobookshelf.org/docs/documentation/server-management/api-keys/) |
| HTTP plugin | `type: "book-club"`, the adapter endpoint URL and an optional bearer token or Basic credentials | Bring catalogs from another service using the [catalog adapter contract](protocol/BOOK-CLUB.md). |

Library connections are the operator's: they live in this file and its environment variables and are never shown in the browser or returned by the API. Only an administrator sees the configured libraries, by id, name and type, and grants individual hosts access to individual libraries in **Admin**. A granted host browses that library's titles from a club they host and may nominate or import from it; members never see a library catalog, only the titles and copies shared into their clubs. Revoking a grant stops new browsing and imports and prevents an import that is still running from publishing; copies already shared stay until the host or an administrator removes them from the reading. Source credentials, media URLs, cover URLs, and upstream identifiers stay on the homelab side of the connection.

### Host a copy for a reading

1. Set "shareFiles": true in the entries of your catalog configuration that the operator allows club hosts to use for file sharing. The example config starts with file sharing off. Use catalogs and books you have permission to share.
2. In **Admin**, make the club's host a host, grant them the library, and allow copy sharing for their profile. Administrators can import without either grant.
3. As the club host, open **Library** in the browser, find the edition, and choose **Share ebook for current reading** or **Share audiobook for current reading**. You can also choose the copy while starting a new catalog reading.
4. Members can download from **Club copy**. Enve for iOS imports and links the copy using **Download Club Copy**. The browser downloads individual files with the session cookie, and the audiobook manifest gives compatible clients the track order.

The server imports the bytes once and keeps them beside the SQLite file in a directory ending in .hosted-books, including inside the Compose data volume. `npm run backup` includes both the database and the hosted files it refers to. Downloads work while the original catalog is offline. The host can remove access or publish a replacement. Copies stay available on archived readings until the host removes them or deletes the club, and previously saved downloads remain on members’ devices.

OPDS and Grimmory support direct same-origin EPUB, PDF, MP3, M4A and M4B acquisition files. Audiobookshelf uses its download permission and can import ordered multipart MP3/M4A/M4B audiobooks or a primary EPUB/PDF. Purchased, borrowed, indirect, and sample OPDS acquisition links are excluded. Set BOOK_CLUB_COPY_MAX_BYTES to override the 4 GiB per-edition limit. The SQLite reference runtime provides file hosting on one homelab instance.

### Read and listen in the browser

Members open a hosted copy in the browser reader, a separate page at `/reader/` on the same address and session that links back to the club. EPUB books are rendered by [Foliate](https://github.com/johnfactotum/foliate-js) (pinned in `ThirdParty/foliate-js`), PDFs by PDF.js, and audiobooks play from the hosted files with byte ranges. Each member's place is saved privately per read (an EPUB CFI, PDF page or audio time) and is never exposed to other accounts through the website or API; sharing progress with the club remains a separate opt-in. The server operator can read stored data and backups. Book content is treated as untrusted: the reader limits and sanitizes the archive before Foliate sees it, and book scripts, remote resources and external links are not loaded.

What the browser reader does not do:

- **EPUB.** Book scripts, SVG documents and inline SVG drawings, audio, video and media overlays are left out; a bitmap picture wrapped in SVG is kept. Links that leave the book are shown as plain text, and nothing is fetched from outside the book. A chapter that is not well-formed XHTML is replaced by a short notice. A book over 64 MB, with more than 4,000 files, or protected by rights management is refused with a reason, and its download link stays available. There is no in-book search.
- **PDF.** One page is shown at a time. Links, form fields and scripts inside a PDF are inactive, password-protected PDFs are refused, and JPEG 2000 images stay blank.
- **Audiobooks.** Chapters and exact whole-book progress need timing from the library, which only Audiobookshelf supplies. Other multi-file audiobooks show progress within the current part until the browser has read every part's length.
- **Sync.** The reader never reads or writes a member's Audiobookshelf or Grimmory progress, and a saved place is never carried over to a different copy. A saved EPUB place is specific to this reader and copy.
- **Browsers.** The reader needs a browser that displays `blob:` documents in frames. Some embedded in-app browsers do not; the reader then says so and offers the download instead of a blank page.

The reader page has its own Content Security Policy so Foliate can lay out sanitized chapters: it permits inline and `blob:` styles, `blob:` images, fonts and frames, and same-origin media, workers and API calls, while scripts stay `'self'` only and each chapter carries a stricter policy of its own. Every other page keeps the original policy. The reader page also sets `frame-ancestors 'self'` instead of `'none'`: each chapter is a `blob:` document that inherits the reader page's policy and is framed by that page, so `'none'` leaves the chapter blank in Safari, while `'self'` still stops any other site from framing the reader. Saving positions needs hosted copies, so the Cloudflare Worker does not offer it.

### Connect another app or service

Start with [the protocol draft](protocol/BOOK-CLUB.md) and [OpenAPI document](protocol/openapi.json). An instance publishes its capabilities, registration policy and source link at `/v1/discovery` and its API description at `/openapi.json`. An independent client creates or signs in to profiles with `POST /v1/accounts` and `POST /v1/sessions`, keeps the bearer token, joins clubs, checks in, publishes progress with member consent, and reads or writes discussions and notes via the same API. Enve for iOS can discover and connect to multiple instances, sign in with passwords or recovery keys, and follow sign-up and club invitations. It shows the destination before requesting credentials and keeps each connection separate. Automatic progress sharing remains opt-in; library-provider credentials stay on the device. Administrators must grant host status before an app can create a club.

To allow a separately hosted browser client, set `BOOK_CLUB_WEB_ORIGINS` to a comma-separated list of its exact origins, such as `https://reader.example.net`. Such clients use bearer sessions; cookie credentials are never granted cross-origin. The bundled client uses the same origin as the API and needs no CORS setting.

### Browser session security

The bundled client signs in through `POST /v1/browser/sessions`, which sets an HttpOnly, SameSite=Strict cookie (`__Host-book_club_session` over HTTPS) and never returns the token to JavaScript. Every non-GET request must carry the `X-CSRF-Token` value from `/v1/me` and an `Origin` header equal to the configured public origin, and any request with a JSON body must declare `Content-Type: application/json`. Sign-in attempts are throttled per username and per client address before any password derivation, failed sign-ins do not reveal whether a username exists, and a cookie token is never accepted as a bearer token or vice versa. Over HTTPS the service also sends `Strict-Transport-Security`.

## What each runtime and client supports

| | Homelab (Node + SQLite) | Cloudflare Worker (D1) |
| --- | --- | --- |
| Bundled browser client at `/` and `/reader/` | yes | no; the Worker serves only `/v1` |
| Password sign-in, browser cookie sessions, setup CLI | yes | no; recovery-key profiles and bearer sessions only |
| Catalogs, hosted copies, browser reader and saved places | yes | no |
| Backup, restore and upgrade check tools | yes | no; use D1's own export and Time Travel |
| Diagnostics | schema, storage, origin and proxy checks | accounts, registration and D1 migrations only |

`/v1/discovery` lists exactly what an instance offers, and clients should hide anything it does not list.

- **Browser.** The bundled client is the complete client for every feature listed in discovery. It works on one instance per address, sends no email or push notifications, and has the reader limits described in [Read and listen in the browser](#read-and-listen-in-the-browser).
- **Enve for iOS.** Connects to several instances and covers clubs, reading plans, check-ins, opted-in progress, discussion threads, nominations and polls, notes and club copies. Profiles, the social feed, shelves, the journal, reading moments, scrapbooks, sessions, meeting polls and administration are browser-only for now.
- **Enve for Android.** Uses the single instance set at build time and hides Clubs when none is set.

## Release checklist

From `BookClubsServer` on the commit you intend to release:

1. `npm run test:homelab` runs the self-contained SQLite, accounts, roles, social, community, experience and reader suites.
2. `node scripts/verify-release.mjs` installs from scratch against a throwaway database and walks the release path: setup CLI, invitation-only defaults, administrator, host and member sign-up, a welcome invitation into the first club, role denials, check-in, opted-in progress, discussion, a hosted copy from a local fixture catalog, the loopback-only browser-session boundary and CSRF, diagnostics without secrets or paths, every bundled asset and its references, an online backup, the upgrade check, refusal of a tampered backup and an occupied path, and a restored restart with the catalog offline.
3. `node scripts/verify-release.mjs --docker` builds the image and repeats the walkthrough, without catalogs, against a container on a random loopback port, including the licence label and backup and restore inside the container.
4. For Worker changes, `npm ci`, `npm run seed:worker` and `npm run dev`, then `npm test` in a second terminal.
5. Update [protocol/BOOK-CLUB.md](protocol/BOOK-CLUB.md) and [protocol/openapi.json](protocol/openapi.json) with any API change, then tag the release.

The release check never reads your shell environment, `.env`, `config/` or `data/`, listens only on `127.0.0.1`, and removes its temporary folder, processes and fixture catalog even when a check fails or it is interrupted. In Docker mode it uses the current Docker context and creates only the image `enve-book-club-verify:<run>`, the container `enve-book-club-verify-<run>` and that container's anonymous data volume, and removes all three afterward; layers stay in Docker's build cache like any build. It never prunes or touches other images, containers or volumes. The catalog plugins are exercised against fixtures only. Before releasing a change to a plugin, also browse and import from disposable Audiobookshelf and Grimmory instances seeded with generated books.

## Develop the Worker and native clients

The Cloudflare runtime remains available for recovery-key profiles and bearer sessions. It does not offer password sign-in, browser sessions, or the setup CLI, and `/v1/discovery` advertises exactly that. From `BookClubsServer`:

```sh
npm ci
npm run migrate
npm run dev
```

The local Worker listens on `http://127.0.0.1:8794` with the same defaults as production: invitation-only registration and new profiles as members. Before the first run, seed the isolated local D1 database with `npm run seed:worker`: it applies the migrations, sets open registration in that local database only, and creates one administrator whose recovery key it writes to the ignored `.wrangler/seed/admin.json`. The conformance suite signs in with that key to promote its test hosts, and you can use it the same way for the native debug apps. Pass `-- --persist-to DIR` to seed a separate state directory and start `wrangler dev` with the same `--persist-to`, setting `ENVE_CLUBS_ADMIN_SEED=DIR/seed/admin.json` for the tests. Run `npm test` in a second terminal for HTTP tests against the Worker plus the self-hosted implementation. Run `npm run test:homelab` for the self-contained SQLite, accounts and catalog suites. The iOS debug app accepts `ENVE_CLUBS_SERVICE_URL=http://127.0.0.1:8794` in the simulator environment and adds that loopback address as a connected server. In Xcode, set it under Run → Arguments → Environment Variables. Without it, open Book Clubs in the Library’s More menu and connect a server by its address or an invitation link; the app checks the address and shows it before asking for a sign-in. Hearth shows a Book Club Books row with the current reads from every server you are signed in to.

For the iOS flows, set `TEST_RUNNER_ENVE_CLUBS_UI_TEST_URL=http://127.0.0.1:8794`, select the `UISmokeTests` plan, and run `enveUITests/BookClubsUITests` on an iPhone Air simulator. New profiles are members, so the fixture signs in as the local administrator, creates sign-up invitations when registration is invitation-only, and promotes its test host before that host creates a club. Name the administrator with one of `TEST_RUNNER_ENVE_CLUBS_UI_TEST_ADMIN_SEED` (the path to the seed file above), `TEST_RUNNER_ENVE_CLUBS_UI_TEST_ADMIN_RECOVERY_KEY`, or `TEST_RUNNER_ENVE_CLUBS_UI_TEST_ADMIN_USERNAME` with `TEST_RUNNER_ENVE_CLUBS_UI_TEST_ADMIN_PASSWORD`. Use the username and password for an administrator that has a password, because restoring with its recovery key replaces the key. Tests that need the administrator are skipped without one. The hosted-copy tests read a catalog id from `TEST_RUNNER_ENVE_CLUBS_UI_TEST_HOSTED_SOURCE` or `TEST_RUNNER_ENVE_CLUBS_UI_TEST_AUDIO_SOURCE` and grant it to the test host. The two-server test also needs `TEST_RUNNER_ENVE_CLUBS_UI_TEST_SECOND_URL`, a second loopback instance with password sign-in, and an existing member there in `TEST_RUNNER_ENVE_CLUBS_UI_TEST_SECOND_USERNAME` and `TEST_RUNNER_ENVE_CLUBS_UI_TEST_SECOND_PASSWORD`.

For Android, build the debug app with `./gradlew :app:assembleDebug -PenveClubsServiceURL=http://127.0.0.1:8794` from the Android repository. Run `adb reverse tcp:8794 tcp:8794` for the test device, then install the debug APK. Book Clubs opens from the Library menu or an `enve-book://club/join?code=…` invitation. Both apps use the same accounts, memberships, invites, and reading plans.

## Optional Cloudflare hosting

1. Create a dedicated D1 database and an HTTPS hostname for the Worker. Copy `wrangler.jsonc` to the ignored `wrangler.production.jsonc`, replace the local binding’s database name and ID, and configure the Worker route. Keep separate bindings and hosts for staging and production.
2. Apply `npx wrangler d1 migrations apply DB --remote --config wrangler.production.jsonc` against that database. Configure the `CLUB_MODERATOR_TOKEN` secret and the comma-separated `CLUB_BLOCKED_WORDS` with the maintained moderation list. Deploy with the production config after checking the target account and database. `GET /v1/health` verifies the Worker is reachable.
3. Registration on the Worker defaults to invitation-only and new profiles are members, like the homelab runtime. There is no password sign-in and no setup CLI for D1. Seed the first administrator without opening sign-up publicly: generate a 12-character code from the alphabet `A-HJ-NP-Z2-9` and its SHA-256 hex with `node -e 'const c=process.argv[1];crypto.subtle.digest("SHA-256",new TextEncoder().encode(c)).then(d=>console.log(Buffer.from(d).toString("hex")))' CODE`, insert it with `wrangler d1 execute DB --remote --command "INSERT INTO signup_invitations VALUES ('seed', '<hex>', NULL, <now ms>, <expiry ms>, 1, 0)"`, create your profile through `POST /v1/accounts` with that `invitation`, then promote it with `UPDATE accounts SET role = 'admin' WHERE id = '<your account id>'`. From there manage roles, invitations and policy through the `/v1/admin` API with that account's bearer token.
4. Optionally set the Xcode build setting `ENVE_CLUBS_SERVICE_URL` to the HTTPS origin. Enve for iOS then offers that instance as a connection the first time Book Clubs opens, and a member can remove it. The setting is not required on iOS: Book Clubs is always available to adult profiles, and members connect any instance by its address or an invitation. For Android, set the `enveClubsServiceURL` Gradle property to the same HTTPS origin; an unset property hides Clubs in the Android build. Host `books/clubs/join/` and its local JavaScript from the Enve website so recipients can tap an invite in Messages or another app. The invite code travels in the URL fragment, and the page opens it through Enve’s existing custom URL scheme. The iOS app shares that page only for the build-configured instance; invitations to any other instance carry its address in an `enve-book://club/join?origin=…&code=…` link.
5. Publish accurate privacy and support information for club data, verify recovery and deletion, and assign a person to check and resolve reports before offering discussion to users. The Worker exposes open reports to the moderator token at `GET /v1/moderation` and resolves a report with `POST /v1/moderation/{id}` and `{ "removePost": true }` or `false`. Use an operator-only HTTP client and keep that credential out of app builds and logs.

Accounts authenticate with bearer sessions or browser cookies and a separate printable recovery key. Only hashes are stored. A new club invite replaces the active invite, expires after seven days, and can be revoked by the host. The API accepts milliseconds since the Unix epoch for timestamps and versions progress sharing by read, member, and a new epoch when the sharing settings change.

`POST /v1/clubs/join` accepts a `code` and an optional `name` for that club. Omitting `name` keeps an existing club display name or uses the member’s Clubs profile name.

## License and source

This directory is free software under the GNU Affero General Public License v3.0 only; see [LICENSE](LICENSE), which is a copy of the repository license. The Docker image includes the license and records its source location in the `org.opencontainers.image.source` label. Section 13 of the AGPL asks a network service to offer its source: the browser footer and `/v1/discovery` link to `BOOK_CLUB_SOURCE_URL`, which defaults to this repository, so set it to your own repository when you run a modified version. The repository's `NOTICE.md` and third-party notices continue to apply. The browser reader ships unmodified copies of Foliate, zip.js and PDF.js; their provenance and licences are in [public/vendor/NOTICE.md](public/vendor/NOTICE.md).
