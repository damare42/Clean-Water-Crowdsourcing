# Changelog

All notable changes to this project are documented in this file.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added
- Server, first part (P4.1; not released or deployed yet): new module `cwc-server` (Spring
  Boot 4.2, PostgreSQL 16, Flyway). Accounts, registration, login with the desktop app's
  lockout and messages, logout, password change, profile update, server-side sessions
  (cookie with CSRF token for browsers, Bearer token for the desktop app), per-address request
  limits, a `create-admin` command, security headers, problem-detail errors, health checks and
  an OpenAPI document (`docs/api/openapi.json`).
- Server, second part (P4.2): water source and purity reports over the API (file, list with
  a bounding box that may cross the 180th meridian and keyset paging, get by number) and the
  purity history (the same monthly averages as the desktop chart), with the desktop app's
  permissions; schema version 2. New core class `model.BoundingBox`.

- Desktop server mode (P4.3): "Reports are kept: This computer only / Server" on the sign-in
  page (or `-Dcwc.server.url`). Sign-in, registration, profile, password change, reports, map
  and purity history work over the server. The session token stays in memory. A server-ended
  session returns to the sign-in page with the reason (e.g. the ban message), and an
  unreachable server shows a banner with Retry. The server tells a revoked token why (schema
  version 3, `revoked_sessions`).
- Administration over the server (P4.4): `/api/v1/admin` lists accounts (keyset pages), bans,
  unbans, deletes and signs accounts out everywhere, and pages the security log newest first
  without gaps; every action is logged with the administrator's and the account's ids and the
  client address. In server mode the desktop's Accounts and Security log pages now work, with
  "Load more" / "Load older", "Sign out everywhere" and the client address. A nightly job
  deletes security log events older than `cwc.security-log.retention-days` (default 365); it
  is the only code allowed to delete from the log.
- Desktop database import (P4.5): the server command `import-sqlite <file> [--dry-run]
  [--on-conflict=skip|rename|merge-by-email] [--force] [--include-admins]` copies a desktop
  database's accounts (with their passwords, roles and bans) and reports (new numbers, original
  times and values) into the server in one transaction. The file is checked first (read-only,
  known schema version, integrity check) and every row is validated; invalid rows are listed and
  left out. A dry run prints the same report and writes no rows (sequence numbers may be used
  up); the same file is refused again unless `--force`. Each import is recorded in the new
  `imports` table (schema version 4) and as an `IMPORTED` security log event. This is also how a
  second server administrator can be added. The command imports a private copy of the file
  (links, devices and pipes are refused, at most 1 GB), never shows reports under the name of a
  server account they do not belong to, and prints no row data when the database refuses a write.
- While an import runs, filing a report waits at most 2.5 seconds and then answers 503 with
  `Retry-After`; the desktop app says the server is busy and to try again shortly.
- New usernames may not contain invisible characters (Unicode format characters such as
  text-direction controls and zero-width spaces, or control characters), on the desktop and
  on the server; existing accounts with such names can still sign in, and the admin tables show
  the characters spelled out.
- Deployment configuration (P4.6; nothing is deployed): two database roles, a migration role
  that owns the schema and runs Flyway (`CWC_DB_MIGRATION_USER`, `CWC_DB_MIGRATION_PASSWORD`)
  and a runtime role the server connects as, with only the privileges it uses (on the security
  log: insert and read). Security log retention goes through the database function
  `security_log_retain` (schema version 5), which never deletes events younger than 30 days.
  With one role the server warns at start-up. Settings can also come from files
  (`CWC_SECRETS_DIR`, default `/run/secrets`, for Docker secrets).
- Server command `migrate` (migrates the schema and exits) and `CWC_DB_MIGRATIONS=external`,
  with which the server runs no migrations, refuses the migration role's credentials and
  refuses to start while the schema is not up to date. Changing `CWC_DB_USER` takes the former
  runtime role's privileges away.
- `deploy/`: a container image (`Dockerfile`), a Docker Compose stack with PostgreSQL 16, a
  one-shot migrate service and Caddy for automatic HTTPS (passwords as files in
  `deploy/secrets`), `backup.sh` (pg_dump with rotation) and a restore guide, and
  Render and Fly.io examples. README: "Run your own server".
- CI builds the image and starts the Compose stack's database and server (no push), and scans
  the history for secrets with gitleaks.
- Web client, read-only part (P4.7a): the server serves a website. Sign-in, registration and
  sign-out with the API's messages; a map of the reports (Leaflet, markers coloured by
  condition as in the desktop app) with a panel listing the reports in view; the water source
  and purity report lists with "Load more" and each report's page; the purity history as a
  chart and a table. Pages follow the account type (403 page otherwise, recorded like API
  denials); a signed-out visitor goes to the sign-in page, with the reason when the server
  ended the session. "Use my location" asks the browser only on a click; otherwise the map
  starts at the reports or the time zone's area. No inline scripts or styles; keyboard and
  screen-reader friendly; laid out for phones, tablets and desktops.
- The web client's map tiles are configurable: `CWC_TILE_URL`, `CWC_TILE_ATTRIBUTION`,
  `CWC_TILE_MAX_ZOOM` and `CWC_TILE_KEY` (a public browser key); without them the map uses
  OpenStreetMap's tiles and the server warns that this is for development only. Also in the
  Compose stack's settings.
- Browser tests (`web-e2e/`, Playwright and axe-core) and a CI workflow that runs them against
  PostgreSQL 16 with a mock tile server.
- Web client, second part (P4.7b): filing water source and purity reports (the place from the
  fields, a click on a small map or the browser's position; the API's rules and messages at
  each field; the new report's page confirms it), a profile page (name, email, phone, address,
  and the password change, which signs out the account's other sessions), and for
  administrators the accounts (ban, unban, sign out everywhere, delete, each destructive one
  confirmed first) and the security log. Usernames are isolated from the text around them, and
  the administrators' pages spell out invisible characters as the desktop app does.
- The web client's scripts, styles and images are served under a versioned address
  (`/assets/<version>/…`) and may be cached for a year; pages and the API are still never
  stored.

### Changed
- New usernames also may not contain invisible letters and symbols: the Hangul fillers
  (U+115F, U+1160, U+3164, U+FFA0), the blank braille pattern (U+2800), the combining grapheme
  joiner (U+034F), variation selectors (U+FE00–U+FE0F, U+E0100–U+E01EF) and the rest of
  Unicode's default ignorable characters, besides format and control characters as before.
  This applies to registration (desktop, API), `create-admin` and `import-sqlite` (such
  accounts are refused and listed, as before for format characters). Existing accounts with
  such names still sign in. The administrators' tables (desktop and web) and the import report
  spell these characters out too, and U+2028/U+2029 in stored text.
- The security log keeps events for at least 30 days: `CWC_SECURITY_LOG_RETENTION_DAYS`
  below 30 is refused at start-up (it was 1).
- The admin API checks the Admin permission before it looks at the request's parameters, so
  every other account gets 403 (and a security log entry), never 400 or 404.
- Changing the password on the server no longer records a "Login succeeded" event
  (new core method `AuthService.verifyPassword`).
- Desktop server mode: a late refusal of an earlier session no longer ends a newer one; events
  from a connection no longer in use are dropped; each backend has its own background thread.
- The security log and the server's text checks also treat the Unicode line and paragraph
  separators (U+2028, U+2029) as line breaks.
- `cwc-core` may only use the `java.base` and `java.logging` JDK modules (compiler check).
- The release workflow builds and tests only the desktop app and the core.
- CI: each job of the CI, web end-to-end and release workflows keeps its own Maven cache
  (downloaded artifacts and the Maven distribution; the project's own artifacts are never
  installed, so never cached), and after a pom change starts from the latest one instead of
  downloading everything again; a release on Linux starts from the CI build's cache. All
  workflows retry a Maven Central answer of 429 or 503 up to 6 times, waiting 10 to 60 s.
- `CWC_TILE_HOST` is replaced by `CWC_TILE_URL` (and its companions above). The
  Content-Security-Policy now starts with `default-src 'none'` and allows the tile origin for
  images and data (`img-src`, `connect-src`), never a wildcard.

### Fixed
- An administrator unbanning their own account was refused with "You cannot ban your own
  account"; it now says "You cannot unban your own account" (core, API and desktop).
- A web page for a report number that does not exist answers 404 (it answered 200 and the page
  said there was no such report).
- The purity history chart's labels are legible on a phone, with rounder tick values.
- A browser's CSRF token was cleared by every signed-in request (Spring Security's session
  strategy), so a write right after another request was refused; the token now stays valid
  until sign-in or sign-out replaces it.
- If the runtime grants migration fails, the start-up error names it instead of "version null".
- A CSRF token of the right length that could not be decoded (e.g. a random value) made the
  server answer 500 and log an error, also without signing in; it is now the ordinary 403
  "The CSRF token is missing or not valid".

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

[Unreleased]: https://github.com/damare42/Clean-Water-Crowdsourcing/compare/v1.0.0...HEAD
[1.0.0]: https://github.com/damare42/Clean-Water-Crowdsourcing/releases/tag/v1.0.0
