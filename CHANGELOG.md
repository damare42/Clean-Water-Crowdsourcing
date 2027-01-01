# Changelog

All notable changes to this project are documented in this file.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.1.1] - 2027-01-01

This release prepares the server for running as a public site. It adds a privacy notice, a
deployment runbook, and safer defaults in the Docker Compose setup. For the desktop app, the
only change is a link to the server's privacy notice in server mode. Reports kept on this
computer and the database file are unchanged.

If you run a server, update it from this release's tag, following "Updates" in the README.
Before the update, set the new operator settings `CWC_OPERATOR_NAME`, `CWC_OPERATOR_CONTACT`
and `CWC_PRIVACY_BACKUP_RETENTION` in `deploy/.env`. The server starts without them. While the
name or the contact is missing it warns, and the privacy notice says that the operator has not
named themselves. Without the retention, it says that the operator has not stated how long
backups are kept. The database schema is unchanged (version 5), so going back to 1.1.0 needs no
restore. The database image is now pinned to `postgres:16.16-trixie` (1.1.0 used
`postgres:16`). Before updating, check which Debian release your database runs on with `docker
compose exec db grep VERSION_CODENAME /etc/os-release`. If it is not `trixie`, do this update
as described in "PostgreSQL's Debian release" in the README (a backup, then the new image, then
rebuilding the indexes), because a different Debian release can sort text differently. The
server and its web client are still released as source code only, and the installers below
contain the desktop app only.

### Added
- `docs/DEPLOYMENT.md`: a runbook from an empty VPS to a running site (host hardening, DNS,
  the first start and its checks, nightly backups with an encrypted off-site copy, the restore
  drill, monitoring, updates and the way back, importing desktop databases).
- Web client: a privacy notice at `/privacy`, readable without an account and linked from the
  sign-in and registration pages and the footer. It says what the server keeps, why and for
  how long, from its real settings (accounts, reports, sessions and cookies, the security log,
  failed sign-ins, the map tile provider, account deletion), and what the operator states with
  the new settings `CWC_OPERATOR_NAME`, `CWC_OPERATOR_CONTACT`, `CWC_PRIVACY_BACKUP_RETENTION`,
  `CWC_PRIVACY_ACCESS_LOG` and `CWC_PRIVACY_SERVER_LOG` (plain text), including what the
  server's and the database's own logs hold. The server warns at start-up while the operator
  has not named themselves. With `CWC_PRIVACY_URL` (`https://` only) `/privacy` redirects to
  the operator's own notice. `deploy/compose.yaml` passes the settings through and describes
  Caddy's access log and the server's and database's logs by default.
- Desktop app: with a server, the sign-in and registration pages link to the server's privacy
  notice (opened in the browser).

### Changed
- `deploy/compose.yaml`: every service's logs are limited to 5 files of 10 MB (Docker's
  `json-file` driver); before, they grew without limit. CI checks the limits on all five
  services.
- `deploy/`: the base images are pinned by tag and digest: Temurin 17.0.21.1 JDK (build) and
  21.0.13.1 JRE (run; before 17.0.16 and 21.0.8), PostgreSQL 16.16 on Debian trixie (the Debian
  release is fixed in the tag, as a newer glibc can change the text sort order) and Caddy
  2.11.9. CI refuses an image without a digest, and Dependabot proposes minor and patch updates
  every week, also for Maven and the workflows' actions. Server updates in the README now use
  release tags; base-image fixes reach a server through a release (README, "Run your own
  server").

### Fixed
- `deploy/RESTORE.md`: copying a backup into the database container needs `sudo`, as
  `deploy/backups` belongs to root (mode 0700); the copy in the container is now removed even
  when `pg_restore` fails.

## [1.1.0] - 2026-12-20

The desktop app can now share reports through a Clean Water Crowdsourcing server. On the
sign-in page, **Reports are kept** offers **Connect to a server…** next to **This computer
only**. Until you choose a server, the app works as before, with the same database file
(`~/.cwc/cwc.db`), which this version reads and writes as 1.0.0 did (it also remembers there
whether you last used a server; 1.0.0 ignores that). Reports kept on this computer can be moved
to a server with the server's `import-sqlite` command. New usernames may no longer contain
invisible characters; existing accounts are not affected.

The server and its web client are new in this release. They come as source code, with a
Dockerfile and a Docker Compose setup for running your own server (see "Run your own server"
in the README). No server program or container image is published and no public server is
hosted, so server mode needs a server that you or your organization runs. The installers
below contain the desktop app only.

### Added
- Desktop: server mode. Sign-in, registration, profile, reports, map and purity history work
  on the server's shared data; when the app is started from source, the server's address can
  also be given with `-Dcwc.server.url=…`. The profile page gets a Password section (a change
  signs out your other sessions). Administrators get the server's Accounts and Security log
  pages, with "Load more" / "Load older", each event's client address and "Sign out
  everywhere". If the server ends the session (it expired, the account was banned, the password
  was changed elsewhere, …), the app returns to the sign-in page with the reason; if the server
  cannot be reached, a banner offers Retry and you stay signed in; while the server imports a
  database, filing a report may say that the server is busy and to try again shortly. The
  session token is kept in memory only, never on disk.
- Server (`cwc-server`, Spring Boot 4.2 with PostgreSQL 16): a JSON API, described in
  `docs/api/openapi.json`, for registration, sign-in with the desktop app's lockout and
  messages, sessions (a cookie with a CSRF token for browsers, a Bearer token for the desktop
  app), the profile and password, water source and purity reports (by area, also across the
  180th meridian, in pages), the purity history (the same monthly averages as the desktop
  chart), and administration of accounts and the security log, with the desktop app's
  permissions. Per-address request limits, security headers, problem-detail errors and health
  checks. Every administrator action is logged with the client address; a nightly job deletes
  security log events older than `cwc.security-log.retention-days` (default 365, at least 30).
- Server commands: `create-admin` (the first administrator), `migrate` (update the database
  schema and exit), and `import-sqlite <file> [--dry-run]
  [--on-conflict=skip|rename|merge-by-email] [--force] [--include-admins]`, which copies a
  desktop database's accounts (with their passwords, roles and bans) and reports (with new
  numbers, their original times and values) into the server in one transaction. The file is
  only read and is checked first; invalid rows are listed and left out; a dry run prints the
  same report without writing; the same file is refused a second time unless `--force`. Each
  import is recorded, also as an "Imported" security log event.
- Web client: the server is also a website. Sign-in and registration; a map of the reports,
  coloured by condition as in the desktop app, with a list of the reports in view; the report
  lists and each report's page; filing water source and purity reports (the place from the
  fields, a click on a map or the browser's position); the purity history as a chart and a
  table; the profile and password change; and for administrators the accounts (ban, unban,
  sign out everywhere, delete) and the security log. Pages follow the account type. "Use my
  location" asks the browser only when clicked. It works with the keyboard and screen readers
  and on phones, tablets and desktops, with a strict Content-Security-Policy (no inline scripts
  or styles). Map tiles are configurable (`CWC_TILE_URL`, `CWC_TILE_ATTRIBUTION`,
  `CWC_TILE_MAX_ZOOM`, `CWC_TILE_KEY`); without them it uses OpenStreetMap's tiles, which is
  for development only.
- Running a server (`deploy/`): a Dockerfile; a Docker Compose stack with PostgreSQL 16, a
  one-shot migration service and Caddy for automatic HTTPS, with passwords kept in files;
  `backup.sh` (pg_dump with rotation) and a restore guide; Render and Fly.io examples. The
  server connects as a database role with only the privileges it uses, while a separate
  migration role owns the schema (`CWC_DB_MIGRATION_USER`, `CWC_DB_MIGRATIONS=external`).
  Settings can also come from files (`CWC_SECRETS_DIR`, for Docker secrets).
- Development: browser tests (`web-e2e/`, Playwright and axe-core); CI runs them, the server's
  tests against PostgreSQL 16, a build of the container image that starts the Compose
  stack's database, migration and server, and a gitleaks secret scan.

### Changed
- New usernames may not contain invisible characters: format and control characters (such as
  text-direction controls and zero-width spaces), the Hangul fillers (U+115F, U+1160, U+3164,
  U+FFA0), the blank braille pattern (U+2800), the combining grapheme joiner (U+034F),
  variation selectors (U+FE00–U+FE0F, U+E0100–U+E01EF) and the rest of Unicode's default
  ignorable characters. So an emoji followed by the selector U+FE0F can no longer be part of a
  new username; the emoji alone still can. This applies to registration in the desktop app
  and on the server, `create-admin` and `import-sqlite` (which lists such accounts and leaves
  them out). Existing accounts with such names still sign in and work as before. The
  administrators' Accounts and Security log tables (desktop and web) and the import report
  spell these characters out, as well as the Unicode line and paragraph separators.
- The security log replaces the Unicode line and paragraph separators (U+2028, U+2029) with
  spaces, as it does control characters.
- Development: `cwc-core` may only use the `java.base` and `java.logging` JDK modules (a
  compiler check); the release workflow builds and tests only the desktop app and the core;
  CI keeps a Maven cache per job and retries Maven Central's "429" and "503" answers up to 6
  times, waiting 10 to 60 s.

### Fixed
- An administrator unbanning their own account was refused with "You cannot ban your own
  account"; it now says "You cannot unban your own account".

## [1.0.0] - 2026-11-29

First packaged release of the desktop app. Reports are stored on this computer only
("This computer only" mode); sharing through a server is planned (Phase 4).

### Added
- Desktop installers for Linux (.deb and .tar.gz), macOS (.dmg and .zip, Apple silicon and
  Intel) and Windows (.msi and .zip), each with its own Java runtime. No Java install is needed.
- MIT licence (`LICENSE`) and third-party notices (`THIRD-PARTY-NOTICES.md`), also included
  in every installer.
- Approximate location at sign-in: from the internet address (ipapi.co) or the computer's time
  zone, or off. Chosen in Profile → Privacy, with a "Locate me" button and an accuracy circle
  on the map (#3).
- Map markers coloured by condition with a legend; the report panel lists the nearest
  reports first, with their distance (#4).
- Modern interface: AtlantaFX theme, sidebar navigation by role, inline sign-in, forms with
  inline validation, toasts, report cards, badges and resizable windows (#2).
- Water purity reports, purity history chart, account administration (ban, unban, delete)
  and security log; Leaflet/OpenStreetMap map with report pins and location picking;
  SQLite storage with PBKDF2 password hashing and login lockout (#1).
- Maven Wrapper, so building needs only a JDK (#1).

### Changed
- The code is split into the modules `cwc-core` (model and services, no JavaFX) and
  `cwc-desktop` (the JavaFX app); the app is started with
  `./mvnw -pl cwc-desktop -am compile javafx:run` (#5).
- The window keeps its size when moving between pages (#2).

### Fixed
- The map is now drawn completely; parts used to stay grey (#2).
- The security log's Detail column wraps instead of cutting text off (#4).

[Unreleased]: https://github.com/damare42/Clean-Water-Crowdsourcing/compare/v1.1.1...HEAD
[1.1.1]: https://github.com/damare42/Clean-Water-Crowdsourcing/compare/v1.1.0...v1.1.1
[1.1.0]: https://github.com/damare42/Clean-Water-Crowdsourcing/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/damare42/Clean-Water-Crowdsourcing/releases/tag/v1.0.0
